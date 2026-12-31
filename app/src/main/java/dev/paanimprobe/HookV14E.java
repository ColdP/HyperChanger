package dev.paanimprobe;

import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.Surface;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import dev.paanimprobe.compat.IXposedHookLoadPackage;
import dev.paanimprobe.compat.XC_MethodHook;
import dev.paanimprobe.compat.XposedBridge;
import dev.paanimprobe.compat.XposedHelpers;
import dev.paanimprobe.compat.XC_LoadPackage;

/**
 * V14-E：ElementSurface 路线最小实验（只做一条边界的验证链，不与 v11/v12 混装）。
 *
 * 设备字节依据（refs/framework.jar、refs/device/miui-services.jar）：
 *   android.app.ElementSurfaceTransition(6/7 参构造、buildSurfaceControl/showSurfaceControl 静态工具)
 *   android.app.ElementSurfaceTransition$ElementSurfaceInfo(Rect,float[,boolean]) + setUseElement
 *   android.app.ISurfaceInfoUpdateCallback(1=updateSurfaceInfo, 2=onTransitionFinish, 3=animationStart)
 *   ActivityOptions.makeElementTransition / getElementSurfaceTransition / setElementSurfaceTransition
 *   services: ActivityStarterImpl.setElementSurfaceTransition(Task,ActivityRecord,ActivityOptions)
 *             -> Task.mTaskStub.setElementSurfaceTransition(est)
 *   services: WindowManagerServiceImpl.getElementChangeByOpenTask(Task, Change)
 *             -> new Change(leash=est.elementSurface, start=info.rect, end=change.endAbsBounds,
 *                cornerRadius=info.roundCorner, flags=0x80000000(IS_ELEMENT),
 *                miuiChange.elementTransitionType=est.elementTransitionType)
 *   services: TransitionImpl.reparentElementSurface() 把 IS_ELEMENT 且 OPEN/TO_FRONT 的 leash
 *             挂到 DisplayContent.getWindowingLayer()
 *   shell   : 桌面注册的 remote filter 含 “NOT flags=IS_ELEMENT”，所以 element Change 不会命中桌面 no-source 接管
 *
 * 默认完整启用负一屏 ElementSurface 动画、关闭回弹缩放与触摸打断。
 */
public class HookV14E implements IXposedHookLoadPackage {

    static final String TAG = "PaV14E";
    static final String PA = "com.miui.personalassistant";
    static final String QSB = "com.android.quicksearchbox";
    static volatile String sHostPkg = PA;

    static boolean isSupportedHostPkg(String pkg) {
        return PA.equals(pkg) || QSB.equals(pkg);
    }

    static boolean isSearchHost() {
        return QSB.equals(sHostPkg);
    }
    static final long OPEN_HIDE_DELAY_MS = 36L;

    static final int CODE_REGISTER_SHELL_CANCEL = 0x50415247; // 'PARG'
    static final int CODE_PA_CANCEL_CLOSE = 0x50414341; // 'PACA'
    static final String IPC_IFACE_WMS = "dev.paanimprobe.V14E";
    static final String IPC_IFACE_SHELL = "dev.paanimprobe.ShellCancel";

    static final long CARD_TTL_MS = 2500L;
    static final long EST_TTL_MS = 1800000L;
    static final long OPEN_ATTACH_TTL_MS = 4000L;

    // ─────────────────────────────────────────────────────────────────────────────
    // 入口
    // ─────────────────────────────────────────────────────────────────────────────

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        try {
            if (isSupportedHostPkg(lp.packageName)) {
                sHostPkg = lp.packageName;
                hookPa(lp);
            } else if ("android".equals(lp.packageName)) {
                hookSystemServer(lp);
            } else if ("com.android.systemui".equals(lp.packageName)) {
                hookSystemUi(lp);
            }
        } catch (Throwable t) {
            log("handleLoadPackage err pkg=" + lp.packageName + " " + Log.getStackTraceString(t));
        }
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // 公共
    // ─────────────────────────────────────────────────────────────────────────────

    static void log(String s) {
        Log.i(TAG, s);
        try {
            XposedBridge.log("[" + TAG + "] " + s);
        } catch (Throwable ignored) {
        }
    }

    static IBinder getWindowServiceBinder() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Object b = sm.getMethod("getService", String.class).invoke(null, "window");
            return (b instanceof IBinder) ? (IBinder) b : null;
        } catch (Throwable t) {
            log("getWindowServiceBinder err " + t);
            return null;
        }
    }

    /** PA 进程用 currentApplication；system_server 用 ActivityThread.getSystemContext()。 */
    static Context appCtx() {
        try {
            Object at = XposedHelpers.callStaticMethod(Class.forName("android.app.ActivityThread"),
                    "currentActivityThread");
            if (at != null) {
                Object app = XposedHelpers.callMethod(at, "getApplication");
                if (app instanceof Context) return (Context) app;
                Object sys = XposedHelpers.callMethod(at, "getSystemContext");
                if (sys instanceof Context) return (Context) sys;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static String str(Object o) {
        return o == null ? "null" : String.valueOf(o);
    }

    static String targetPkg(Intent it) {
        if (it == null) return null;
        String p = it.getPackage();
        if (p == null && it.getComponent() != null) p = it.getComponent().getPackageName();
        if (p == null) {
            try {
                Context c = appCtx();
                if (c != null) {
                    android.content.pm.ResolveInfo ri = c.getPackageManager().resolveActivity(it, 0);
                    if (ri != null && ri.activityInfo != null) {
                        String rp = ri.activityInfo.packageName;
                        if (rp != null && !"android".equals(rp)
                                && !"com.miui.home".equals(rp) && !isSupportedHostPkg(rp)) {
                            p = rp;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return p;
    }

    // ═════════════════════════════════════════════════════════════════════════════
    // 1) PA 进程
    // ═════════════════════════════════════════════════════════════════════════════

    static volatile View sCard;
    static volatile Rect sRect;
    static volatile float sRadius = -1f;
    static volatile long sCardAt;
    static volatile String sCardClass = "";

    static final AtomicInteger sIdGen = new AtomicInteger(0x7A140000);
    static final AtomicInteger sHideSeq = new AtomicInteger(0);
    static final List<SurfaceControl> sSurfaces = new ArrayList<>();
    static final java.util.Set<SurfaceControl> sProtectedCloseSurfaces =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<SurfaceControl, Boolean>());
    static final java.util.IdentityHashMap<View, Integer> sHiddenCardSeqs =
            new java.util.IdentityHashMap<>();
    static volatile Handler sUiHandler;
    static volatile Handler sCopyHandler;
    static volatile SnapCache sSnapCache;
    static volatile Rect sScreenRect;
    static volatile boolean sDumpedFields;
    static volatile View sHiddenCard;
    static volatile float sHiddenCardAlpha = 1f;
    static volatile SurfaceControl sActiveSurface;
    static volatile boolean sElementCallbackStarted;
    static volatile CbBinder sActiveCloseBinder;
    static volatile boolean sCloseAnimActive;
    static volatile long sCloseAnimAt;
    static volatile long sLastInterruptDownTime = -1L;
    static volatile View sJustRestoredCard;
    static volatile long sJustRestoredDownTime = -1L;
    static volatile long sDelayedPreCapDownTime = -1L;

    static void sendPaCancelCloseIpc(String reason) {
        IBinder wm = getWindowServiceBinder();
        if (wm == null) {
            log("PA cancel IPC skipped: window binder null");
            return;
        }
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken(IPC_IFACE_WMS);
            data.writeString(reason != null ? reason : "pa_touch_down");
            boolean ok = wm.transact(CODE_PA_CANCEL_CLOSE, data, null, IBinder.FLAG_ONEWAY);
            log("PA cancel IPC sent ok=" + ok + " reason=" + reason);
        } catch (Throwable t) {
            log("PA cancel IPC err " + Log.getStackTraceString(t));
        } finally {
            data.recycle();
        }
    }

    static final class SnapCache {
        final View card;
        final Rect winRect;
        final long reqAt;
        final CountDownLatch latch = new CountDownLatch(1);
        volatile Bitmap bitmap;
        volatile int result = -1;
        volatile long doneAt;

        SnapCache(View card, Rect winRect, long reqAt, Bitmap bitmap) {
            this.card = card;
            this.winRect = winRect;
            this.reqAt = reqAt;
            this.bitmap = bitmap;
        }
    }

    private void hookPa(final XC_LoadPackage.LoadPackageParam lp) {
        log("HOST loaded pkg=" + sHostPkg + ", sdk=" + android.os.Build.VERSION.SDK_INT);

        // ---- 1.1 卡片点击：抓 rect / radius / View 引用；关闭动画期间任意 ACTION_DOWN 立即打断 ----
        try {
            XposedBridge.hookAllMethods(View.class, "dispatchTouchEvent", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (!sCloseAnimActive) return;
                        MotionEvent ev = (MotionEvent) param.args[0];
                        if (ev == null || ev.getActionMasked() != MotionEvent.ACTION_DOWN) return;
                        if (ev.getDownTime() == sLastInterruptDownTime) return;
                        long now = SystemClock.uptimeMillis();
                        if (now - sCloseAnimAt > 3000L) {
                            sCloseAnimActive = false;
                            sActiveCloseBinder = null;
                            return;
                        }
                        sLastInterruptDownTime = ev.getDownTime();
                        CbBinder cb = sActiveCloseBinder;
                        sCloseAnimActive = false;
                        sActiveCloseBinder = null;
                        if (cb != null) cb.closeInterrupted = true;
                        View targetCard = (cb != null && cb.cardView != null) ? cb.cardView : sCard;
                        View restored = sHiddenCard != null ? sHiddenCard : targetCard;
                        sJustRestoredCard = restored;
                        sJustRestoredDownTime = ev.getDownTime();
                        SurfaceControl sc = cb != null ? cb.surface : sActiveSurface;
                        restoreCardAndHideSurfaceOnDraw(targetCard, sc);
                        sendPaCancelCloseIpc("pa_touch_down");
                        log("PA interrupt close on ACTION_DOWN x=" + ev.getRawX()
                                + " y=" + ev.getRawY() + " restoredCard=" + (restored != null));
                    } catch (Throwable ignored) {
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        MotionEvent ev = (MotionEvent) param.args[0];
                        if (ev == null) return;
                        int a = ev.getActionMasked();
                        if (a != MotionEvent.ACTION_DOWN && a != MotionEvent.ACTION_UP) return;
                        View card = findLaunchSource((View) param.thisObject, 16);
                        if (card == null) {
                            if (isSearchHost() && a == MotionEvent.ACTION_DOWN) {
                                sCard = null;
                                sRect = null;
                                sRadius = -1f;
                                sCardAt = 0L;
                            }
                            return;
                        }
                        Rect r = boundsOf(card);
                        if (r == null || r.width() <= 0 || r.height() <= 0) return;
                        sCard = card;
                        sRect = r;
                        sRadius = radiusOf(card, r);
                        sCardClass = card.getClass().getName();
                        sCardAt = SystemClock.uptimeMillis();
                        if (a == MotionEvent.ACTION_DOWN) {
                            log("CARD class=" + sCardClass + " rect=" + r.toShortString()
                                    + " radius=" + sRadius);
                            SnapCache prev = sSnapCache;
                            boolean needPreCap = prev == null || prev.card != card || (sCardAt - prev.reqAt) > 120L;
                            if (needPreCap && isCardBlurred(card)) {
                                if (card == sJustRestoredCard && ev.getDownTime() == sJustRestoredDownTime) {
                                    if (sDelayedPreCapDownTime != ev.getDownTime()) {
                                        sDelayedPreCapDownTime = ev.getDownTime();
                                        final View capCard = card;
                                        ui().postDelayed(new Runnable() {
                                            @Override
                                            public void run() {
                                                if (sCard == capCard) {
                                                    preCaptureCard(capCard);
                                                }
                                            }
                                        }, 24L);
                                    }
                                } else {
                                    preCaptureCard(card);
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            log("hooked View.dispatchTouchEvent");
        } catch (Throwable t) {
            log("touch hook failed " + t);
        }

        // ---- 1.2 启动出口：ContextImpl / Instrumentation / IActivityTaskManager 漏斗 ----
        hookStart("android.app.ContextImpl", "startActivity", lp);
        hookStart("android.app.ContextImpl", "startActivityAsUser", lp);
        hookStart("android.app.ContextImpl", "startActivityForResult", lp);
        hookStart("android.app.ContextImpl", "startIntentSender", lp);
        hookStart("android.app.ContextImpl", "startActivities", lp);
        hookStart("android.app.ContextImpl", "startActivitiesAsUser", lp);
        hookStart("android.app.Instrumentation", "execStartActivity", lp);
        hookStart("android.app.IActivityTaskManager$Stub$Proxy", "startActivity", lp);
        hookStart("android.app.IActivityTaskManager$Stub$Proxy", "startActivityAsUser", lp);
        hookStart("android.app.IActivityTaskManager$Stub$Proxy", "startActivityIntentSender", lp);

        // ---- 1.3 诊断：负一屏把启动转交给桌面时（transfer_start_activity）不会经过上面任何入口 ----
        try {
            Class<?> cbCls = XposedHelpers.findClassIfExists(
                    "com.miui.personalassistant.core.overlay.AssistantOverlayWindow$LauncherOverlayCallback", lp.classLoader);
            if (cbCls == null) {
                // 兜底：按接口名找
                cbCls = XposedHelpers.findClassIfExists("Ld6/i;", lp.classLoader);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 只对“本次点击的卡片 + 非 PA 目标”注入一次。 */
    private void hookStart(String cls, String name, XC_LoadPackage.LoadPackageParam lp) {
        try {
            Class<?> c = XposedHelpers.findClassIfExists(cls, lp.classLoader);
            if (c == null) {
                log("hookStart: " + cls + " not found");
                return;
            }
            final String tag = cls.substring(cls.lastIndexOf('.') + 1) + "." + name;
            XposedBridge.hookAllMethods(c, name, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Rect r = sRect;
                        boolean fresh = r != null && SystemClock.uptimeMillis() - sCardAt <= CARD_TTL_MS;
                        Class<?>[] ps = paramTypes(param);
                        int intentIdx = -1, intentsIdx = -1, bundleIdx = -1, senderIdx = -1;
                        for (int i = 0; i < ps.length; i++) {
                            if (intentIdx < 0 && Intent.class.isAssignableFrom(ps[i])) intentIdx = i;
                            if (intentsIdx < 0 && Intent[].class == ps[i]) intentsIdx = i;
                            if (senderIdx < 0 && IntentSender.class.isAssignableFrom(ps[i])) senderIdx = i;
                            if (Bundle.class == ps[i]) bundleIdx = i;
                        }
                        Bundle existing = (bundleIdx >= 0 && param.args[bundleIdx] instanceof Bundle)
                                ? (Bundle) param.args[bundleIdx] : null;
                        if (existing != null && existing.containsKey("android:activity.elementSurfaceTransition")) {
                            return;
                        }
                        Intent it = (intentIdx >= 0 && param.args[intentIdx] instanceof Intent)
                                ? (Intent) param.args[intentIdx] : null;
                        if (it == null && intentsIdx >= 0 && param.args[intentsIdx] instanceof Intent[]) {
                            Intent[] arr = (Intent[]) param.args[intentsIdx];
                            for (int i = arr.length - 1; i >= 0; i--) {
                                if (arr[i] != null) {
                                    it = arr[i];
                                    break;
                                }
                            }
                        }
                        // startIntentSender 的 Intent 常常只有 extra（没有 component/package），
                        // 真正目标在 IntentSender 的 creator package 上。
                        String target = null;
                        if (senderIdx >= 0 && param.args[senderIdx] instanceof IntentSender) {
                            target = ((IntentSender) param.args[senderIdx]).getCreatorPackage();
                        }
                        if (target == null) target = targetPkg(it);
                        log("START " + tag + " target=" + target + " intent=" + it
                                + " optsIdx=" + bundleIdx + " cardFresh=" + fresh);
                        if (!fresh || bundleIdx < 0) return;
                        if (target == null) {
                            log("SKIP no-target " + tag);
                            return;
                        }
                        if (isSupportedHostPkg(target)) {
                            log("SKIP self target " + target);
                            return;
                        }
                        Bundle merged = buildOptions(target, new Rect(r), existing);
                        if (merged != null) {
                            param.args[bundleIdx] = merged;
                            log("INJECT ok " + tag + " target=" + target + " rect=" + r.toShortString()
                                    + " radius=" + sRadius + " keys=" + merged.keySet());
                        } else {
                            log("INJECT failed " + tag);
                        }
                    } catch (Throwable t) {
                        log("inject err " + tag + " " + Log.getStackTraceString(t));
                    }
                }
            });
            log("hooked " + tag + " (" + c.getDeclaredMethods().length + " methods seen)");
        } catch (Throwable t) {
            log("hookStart " + cls + "." + name + " failed " + t);
        }
    }

    static Class<?>[] paramTypes(XC_MethodHook.MethodHookParam param) {
        if (param.method instanceof Method) {
            return ((Method) param.method).getParameterTypes();
        }
        return ((java.lang.reflect.Constructor<?>) param.method).getParameterTypes();
    }

    /** 把 element transition 的 Bundle 合并进既有 options，不覆盖其它字段。 */
    static Bundle buildOptions(String target, Rect r, Bundle existing) {
        try {
            Object est = buildElementTransition(target, r);
            if (est == null) return null;
            Object opts = XposedHelpers.callStaticMethod(ActivityOptions.class,
                    "makeElementTransition", est);
            if (opts == null) {
                log("makeElementTransition returned null");
                return null;
            }
            Bundle ours = (Bundle) XposedHelpers.callMethod(opts, "toBundle");
            Bundle merged = existing != null ? new Bundle(existing) : new Bundle();
            if (ours != null) merged.putAll(ours);
            return merged;
        } catch (Throwable t) {
            log("buildOptions err " + Log.getStackTraceString(t));
            return null;
        }
    }

    static Object buildElementTransition(String target, Rect r) {
        try {
            CbBinder prevClose = sActiveCloseBinder;
            if (prevClose != null && prevClose.closeRequested && prevClose.cardView != null) {
                scheduleRestoreSourceCard(prevClose.cardView, 450L);
            }
            releaseIdleSurfaces();
            Rect screenRect = resolveScreenRect(sCard);
            int screenW = Math.max(1, screenRect.width());
            int screenH = Math.max(1, screenRect.height());
            int cardW = Math.max(1, r.width());
            int cardH = Math.max(1, r.height());
            float k = Math.min(screenW / (float) cardW, screenH / (float) cardH);
            int scaledW = Math.max(1, Math.round(cardW * k));
            int scaledH = Math.max(1, Math.round(cardH * k));

            int id = sIdGen.incrementAndGet();
            Class<?> infoCls = Class.forName("android.app.ElementSurfaceTransition$ElementSurfaceInfo");
            float radius = sRadius > 0f ? sRadius : 24f;
            Object info = infoCls.getConstructor(Rect.class, float.class).newInstance(new Rect(r), radius);
            infoCls.getMethod("setUseElement", boolean.class).invoke(info, true);

            SurfaceControl child = createChildSurface(new Rect(0, 0, screenW, screenH), "pa14e_" + Integer.toHexString(id));
            if (child != null) {
                drawSnapshot(child, sCard, cardW, cardH, screenW, screenH, scaledW, scaledH, k, radius);
                initGeometry(child, r, scaledW, scaledH, k, radius);
                synchronized (sSurfaces) {
                    sSurfaces.add(child);
                }
                sActiveSurface = child;
                sElementCallbackStarted = false;
                scheduleDestroy(child, EST_TTL_MS);
            }

            CbBinder binder = new CbBinder(r, radius, child, sCard);
            Object cb = makeUpdateCallback(binder);
            if (child != null) {
                scheduleOpenCleanup(child, binder, 1200L);
            }

            Class<?> estCls = Class.forName("android.app.ElementSurfaceTransition");
            Class<?> cbCls = Class.forName("android.app.ISurfaceInfoUpdateCallback");
            Object est = estCls.getConstructor(int.class, String.class, String.class,
                    SurfaceControl.class, infoCls, cbCls)
                    .newInstance(id, sHostPkg, target, child, info, cb);
            log("EST built id=" + Integer.toHexString(id) + " target=" + target
                    + " rect=" + r.toShortString() + " buf=" + screenW + "x" + screenH
                    + " scaled=" + scaledW + "x" + scaledH + " k=" + k
                    + " radius=" + radius + " useElement=true"
                    + " surface=" + str(child) + " cb=" + (cb != null));
            return est;
        } catch (Throwable t) {
            log("buildElementTransition err " + Log.getStackTraceString(t));
            return null;
        }
    }

    static Object viewRootImplOf(View v) {
        if (v == null) return null;
        try {
            Class<?> estCls = Class.forName("android.app.ElementSurfaceTransition");
            Object vri = estCls.getMethod("getViewRootImplByView", View.class).invoke(null, v);
            if (vri != null) return vri;
        } catch (Throwable ignored) {
        }
        View[] candidates = new View[]{v, v.getRootView()};
        for (View c : candidates) {
            if (c == null) continue;
            try {
                Object ai = XposedHelpers.getObjectField(c, "mAttachInfo");
                if (ai == null) continue;
                Object vri = XposedHelpers.getObjectField(ai, "mViewRootImpl");
                if (vri != null) return vri;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    static Surface rawSurfaceOfVri(Object vri) {
        if (vri == null) return null;
        try {
            Object s = XposedHelpers.getObjectField(vri, "mSurface");
            if (s instanceof Surface && ((Surface) s).isValid()) {
                return (Surface) s;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static boolean isCardBlurred(View card) {
        if (card == null) return false;
        try {
            Object r = XposedHelpers.callMethod(card, "supportWidgetBackgroundBlur");
            if (Boolean.TRUE.equals(r)) return true;
        } catch (Throwable ignored) {
        }
        try {
            Object r = XposedHelpers.callMethod(card, "getMiViewBlurMode");
            if (r instanceof Integer && ((Integer) r) != 0) return true;
        } catch (Throwable ignored) {
        }
        try {
            Object r = XposedHelpers.callMethod(card, "getMiBackgroundBlurMode");
            if (r instanceof Integer && ((Integer) r) != 0) return true;
        } catch (Throwable ignored) {
        }
        try {
            Object r = XposedHelpers.callMethod(card, "getMiBackgroundBlendColors");
            if (r instanceof List && !((List<?>) r).isEmpty()) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    static Rect windowRectOf(View card, Object vri) {
        if (card == null) return null;
        int w = card.getWidth();
        int h = card.getHeight();
        if (w <= 0 || h <= 0) return null;
        int[] loc = new int[2];
        card.getLocationInWindow(loc);
        int left = loc[0];
        int top = loc[1];
        int surfW = 0;
        int surfH = 0;
        if (vri != null) {
            try {
                Object lp = XposedHelpers.getObjectField(vri, "mWindowAttributes");
                if (lp != null) {
                    Object siObj = XposedHelpers.getObjectField(lp, "surfaceInsets");
                    if (siObj instanceof Rect) {
                        Rect si = (Rect) siObj;
                        if (si.left > 0) left += si.left;
                        if (si.top > 0) top += si.top;
                    }
                }
            } catch (Throwable ignored) {
            }
            try {
                Object pt = XposedHelpers.getObjectField(vri, "mLastSurfaceSize");
                if (pt instanceof android.graphics.Point) {
                    surfW = ((android.graphics.Point) pt).x;
                    surfH = ((android.graphics.Point) pt).y;
                }
            } catch (Throwable ignored) {
            }
        }
        if (surfW <= 0 || surfH <= 0) {
            try {
                View root = card.getRootView();
                if (root != null) {
                    surfW = root.getWidth();
                    surfH = root.getHeight();
                }
            } catch (Throwable ignored) {
            }
        }
        if (surfW <= 0 || surfH <= 0) {
            Rect sr = sScreenRect;
            if (sr != null) {
                surfW = sr.width();
                surfH = sr.height();
            }
        }
        int right = left + w;
        int bottom = top + h;
        if (surfW > 0 && surfH > 0) {
            left = Math.max(0, Math.min(left, surfW - 1));
            top = Math.max(0, Math.min(top, surfH - 1));
            right = Math.max(left, Math.min(right, surfW));
            bottom = Math.max(top, Math.min(bottom, surfH));
        } else {
            left = Math.max(0, left);
            top = Math.max(0, top);
            right = Math.max(left, right);
            bottom = Math.max(top, bottom);
        }
        if (right <= left || bottom <= top) return null;
        return new Rect(left, top, right, bottom);
    }

    static Handler copyHandler() {
        Handler h = sCopyHandler;
        if (h == null) {
            synchronized (HookV14E.class) {
                if (sCopyHandler == null) {
                    HandlerThread ht = new HandlerThread("PaV14E-Copy");
                    ht.setDaemon(true);
                    ht.start();
                    sCopyHandler = new Handler(ht.getLooper());
                }
                h = sCopyHandler;
            }
        }
        return h;
    }

    static SnapCache preCaptureCard(View card) {
        if (card == null) return null;
        try {
            Object vri = viewRootImplOf(card);
            Surface surf = rawSurfaceOfVri(vri);
            if (surf == null) return null;
            Rect winRect = windowRectOf(card, vri);
            if (winRect == null || winRect.width() <= 0 || winRect.height() <= 0) return null;
            Bitmap dst = Bitmap.createBitmap(winRect.width(), winRect.height(), Bitmap.Config.ARGB_8888);
            final SnapCache cache = new SnapCache(card, winRect, SystemClock.uptimeMillis(), dst);
            sSnapCache = cache;
            try {
                PixelCopy.request(surf, winRect, dst, new PixelCopy.OnPixelCopyFinishedListener() {
                    @Override
                    public void onPixelCopyFinished(int copyResult) {
                        cache.result = copyResult;
                        cache.doneAt = SystemClock.uptimeMillis();
                        cache.latch.countDown();
                    }
                }, copyHandler());
            } catch (Throwable reqErr) {
                cache.result = -2;
                cache.doneAt = SystemClock.uptimeMillis();
                cache.latch.countDown();
                log("preCapture request err " + reqErr);
            }
            return cache;
        } catch (Throwable t) {
            log("preCaptureCard err " + t);
            return null;
        }
    }

    static Bitmap obtainGpuSnapshot(View card, long timeoutMs) {
        if (card == null) return null;
        try {
            SnapCache cache = sSnapCache;
            long now = SystemClock.uptimeMillis();
            if (cache == null || cache.card != card || (now - cache.reqAt) > CARD_TTL_MS) {
                cache = preCaptureCard(card);
            }
            if (cache == null) return null;
            try {
                cache.latch.await(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            if (cache.result == PixelCopy.SUCCESS && cache.bitmap != null && !cache.bitmap.isRecycled()) {
                return cache.bitmap;
            }
            log("pixelCopy miss result=" + cache.result + " elapsed="
                    + (SystemClock.uptimeMillis() - cache.reqAt) + "ms");
        } catch (Throwable t) {
            log("obtainGpuSnapshot err " + t);
        }
        return null;
    }

    /** 取卡片所在窗口的根 SurfaceControl。Android 17 的 ViewRootImpl 字段名是 mSurfaceControl（mSurface 已是 Surface）。 */
    static SurfaceControl surfaceOfVri(Object vri) {
        if (vri == null) return null;
        String[] names = new String[]{"mSurfaceControl", "mSurface"};
        for (String n : names) {
            try {
                Object sc = XposedHelpers.getObjectField(vri, n);
                if (sc instanceof SurfaceControl) return (SurfaceControl) sc;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    static SurfaceControl parentSurfaceOf(View v) {
        if (v == null) return null;
        // 1) MIUI 自带 helper（静态作用域外的类，反射调用）
        try {
            Class<?> estCls = Class.forName("android.app.ElementSurfaceTransition");
            Object vri = estCls.getMethod("getViewRootImplByView", View.class).invoke(null, v);
            SurfaceControl sc = surfaceOfVri(vri);
            if (sc != null) {
                log("parent via getViewRootImplByView");
                return sc;
            }
        } catch (Throwable t) {
            log("getViewRootImplByView err " + t);
        }
        // 2) 公共 API
        try {
            Object o = View.class.getMethod("getRootSurfaceControl").invoke(v);
            if (o instanceof SurfaceControl) {
                log("parent via getRootSurfaceControl");
                return (SurfaceControl) o;
            }
        } catch (Throwable t) {
            log("getRootSurfaceControl err " + t);
        }
        // 3) 反射 mAttachInfo.mViewRootImpl
        View[] candidates = new View[]{v, v.getRootView()};
        for (View c : candidates) {
            if (c == null) continue;
            try {
                Object ai = XposedHelpers.getObjectField(c, "mAttachInfo");
                if (ai == null) continue;
                Object vri = XposedHelpers.getObjectField(ai, "mViewRootImpl");
                SurfaceControl sc = surfaceOfVri(vri);
                if (sc != null) {
                    log("parent via mAttachInfo (" + c.getClass().getSimpleName() + ")");
                    return sc;
                }
            } catch (Throwable t) {
                log("parent reflect err " + t);
            }
        }
        return null;
    }
    static SurfaceControl createChildSurface(Rect r, String name) {
        View card = sCard;
        SurfaceControl parent = parentSurfaceOf(card);
        if (parent == null) {
            log("no parent surface (card=" + (card != null) + ")");
            return null;
        }
        try {
            Class<?> est = Class.forName("android.app.ElementSurfaceTransition");
            Method m = est.getMethod("buildSurfaceControl", Rect.class, String.class, SurfaceControl.class);
            Object sc = m.invoke(null, r, name, parent);
            if (sc instanceof SurfaceControl) {
                log("child surface via buildSurfaceControl ok " + sc);
                return (SurfaceControl) sc;
            }
        } catch (Throwable t) {
            log("buildSurfaceControl err " + t);
        }
        try {
            SurfaceControl.Builder b = new SurfaceControl.Builder()
                    .setBufferSize(Math.max(1, r.width()), Math.max(1, r.height()))
                    .setName(name)
                    .setParent(parent)
                    .setFormat(1)
                    .setOpaque(false);
            try {
                XposedHelpers.callMethod(b, "setBLASTLayer");
            } catch (Throwable ignored) {
            }
            SurfaceControl sc = b.build();
            log("child surface via Builder ok " + sc);
            return sc;
        } catch (Throwable t) {
            log("SurfaceControl.Builder err " + Log.getStackTraceString(t));
            return null;
        }
    }

    /** 从卡片内部底边采样背景色（取非透明像素中位数亮度），用于动画中段下方延伸区兜底填充。 */
    static int sampleBottomEdgeBgColor(Bitmap bmp) {
        if (bmp == null) return 0;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 0 || h <= 0) return 0;
        int inset = Math.max(6, Math.min(18, h / 12));
        int y = Math.max(0, h - inset);
        int[] xs = new int[]{
                Math.min(w - 1, Math.max(0, w * 20 / 100)),
                Math.min(w - 1, Math.max(0, w * 35 / 100)),
                Math.min(w - 1, Math.max(0, w * 50 / 100)),
                Math.min(w - 1, Math.max(0, w * 65 / 100)),
                Math.min(w - 1, Math.max(0, w * 80 / 100))
        };
        List<Integer> valid = new ArrayList<>(5);
        for (int x : xs) {
            int px = bmp.getPixel(x, y);
            if ((px >>> 24) >= 20) {
                valid.add(px);
            }
        }
        if (valid.isEmpty()) return 0;
        java.util.Collections.sort(valid, new java.util.Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                int la = 299 * ((a >> 16) & 0xFF) + 587 * ((a >> 8) & 0xFF) + 114 * (a & 0xFF);
                int lb = 299 * ((b >> 16) & 0xFF) + 587 * ((b >> 8) & 0xFF) + 114 * (b & 0xFF);
                return Integer.compare(la, lb);
            }
        });
        return valid.get(valid.size() / 2);
    }

    /**
     * 方案 A：在全屏尺寸 buffer 上按等比因子 k 预放大绘制卡片，并与桌面 windowCrop / scale 精确抵消。
     * 圆角交给 SurfaceFlinger 的 setCornerRadius 动态过渡，同时对 RenderNode 毛玻璃/透明底卡片使用 PixelCopy 保留真实 GPU 背景。
     */
    static void drawSnapshot(SurfaceControl sc, View card, int cardW, int cardH,
                             int screenW, int screenH, int scaledW, int scaledH, float k, float radius) {
        if (card == null) {
            log("drawSnapshot: no card view");
            return;
        }
        Bitmap raw = null;
        Surface s = null;
        try {
            boolean blurred = isCardBlurred(card);
            boolean wantGpu = blurred;
            Bitmap gpuBmp = wantGpu ? obtainGpuSnapshot(card, 35L) : null;
            int bgColor = 0;

            if (gpuBmp == null) {
                raw = Bitmap.createBitmap(cardW, cardH, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(raw);
                float sx = card.getWidth() > 0 ? cardW / (float) card.getWidth() : 1f;
                float sy = card.getHeight() > 0 ? cardH / (float) card.getHeight() : 1f;
                c.scale(sx, sy);
                card.draw(c);
                bgColor = sampleBottomEdgeBgColor(raw);
                if (bgColor == 0 && !wantGpu) {
                    gpuBmp = obtainGpuSnapshot(card, 45L);
                }
            }

            if (gpuBmp != null) {
                bgColor = sampleBottomEdgeBgColor(gpuBmp);
            }

            s = (Surface) Surface.class.getConstructor(SurfaceControl.class).newInstance(sc);
            Canvas cc = s.lockCanvas(null);
            if (cc != null) {
                try {
                    cc.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR);
                    if (gpuBmp != null) {
                        if (bgColor != 0) {
                            cc.drawColor(bgColor);
                        }
                        int save = cc.save();
                        Path clip = new Path();
                        float rScaled = Math.max(0f, radius * k);
                        clip.addRoundRect(0f, 0f, scaledW, scaledH, rScaled, rScaled, Path.Direction.CW);
                        cc.clipPath(clip);
                        Paint gp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                        cc.drawBitmap(gpuBmp, null, new Rect(0, 0, scaledW, scaledH), gp);
                        cc.restoreToCount(save);
                    } else {
                        if (isSearchHost() && raw != null) {
                            int iconBg = sampleIconBgColor(raw);
                            if (iconBg != 0) {
                                bgColor = iconBg;
                                cc.drawColor(bgColor);
                            }
                            Rect srcRect = findOpaqueContentRect(raw);
                            int save = cc.save();
                            cc.clipRect(0, 0, scaledW, scaledH);
                            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                            cc.drawBitmap(raw, srcRect, new Rect(0, 0, scaledW, scaledH), p);
                            cc.restoreToCount(save);
                        } else {
                            if (bgColor != 0 && scaledH < screenH) {
                                Paint bgPaint = new Paint();
                                bgPaint.setColor(bgColor);
                                cc.drawRect(0, scaledH, screenW, screenH, bgPaint);
                            }
                            int save = cc.save();
                            cc.clipRect(0, 0, scaledW, scaledH);
                            boolean drewDirect = false;
                            if (card.getWidth() > 0 && card.getHeight() > 0) {
                                try {
                                    cc.scale(scaledW / (float) card.getWidth(), scaledH / (float) card.getHeight());
                                    card.draw(cc);
                                    drewDirect = true;
                                } catch (Throwable directErr) {
                                    log("drawSnapshot direct scaled draw fallback: " + directErr);
                                }
                            }
                            cc.restoreToCount(save);
                            if (!drewDirect && raw != null) {
                                int fbSave = cc.save();
                                cc.clipRect(0, 0, scaledW, scaledH);
                                Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
                                cc.drawBitmap(raw, null, new Rect(0, 0, scaledW, scaledH), p);
                                cc.restoreToCount(fbSave);
                            }
                        }
                    }
                } finally {
                    s.unlockCanvasAndPost(cc);
                }
            }
            log("snapshot posted [" + (gpuBmp != null ? "GPU" : "SW") + "] buf=" + screenW + "x" + screenH
                    + " card=" + cardW + "x" + cardH
                    + " scaled=" + scaledW + "x" + scaledH
                    + " k=" + k + " bg=0x" + Integer.toHexString(bgColor)
                    + " blurred=" + blurred);
        } catch (Throwable t) {
            log("drawSnapshot err " + Log.getStackTraceString(t));
        } finally {
            if (s != null) {
                try {
                    s.release();
                } catch (Throwable ignored) {
                }
            }
            if (raw != null) raw.recycle();
        }
    }

    /** 起始几何：把全屏 buffer 缩成与桌面首帧一致的卡片矩形，初始 alpha=0 等 Shell/Launcher 首帧接管。 */
    static void initGeometry(SurfaceControl sc, Rect cardRect, int scaledW, int scaledH, float k, float radius) {
        SurfaceControl.Transaction t = null;
        try {
            float invK = k > 0f ? (1f / k) : 1f;
            t = new SurfaceControl.Transaction();
            txn(t, "setWindowCrop", new Class<?>[]{SurfaceControl.class, Rect.class},
                    sc, new Rect(0, 0, scaledW, scaledH));
            txn(t, "setMatrix", new Class<?>[]{SurfaceControl.class, float.class, float.class,
                    float.class, float.class}, sc, invK, 0f, 0f, invK);
            txn(t, "setPosition", new Class<?>[]{SurfaceControl.class, float.class, float.class},
                    sc, (float) cardRect.left, (float) cardRect.top);
            txn(t, "setCornerRadius", new Class<?>[]{SurfaceControl.class, float.class}, sc, radius * k);
            txn(t, "setLayer", new Class<?>[]{SurfaceControl.class, int.class}, sc, 0x3FFFFFF);
            txn(t, "setAlpha", new Class<?>[]{SurfaceControl.class, float.class}, sc, 0f);
            txn(t, "show", new Class<?>[]{SurfaceControl.class}, sc);
            t.apply();
            log("initGeometry done invK=" + invK + " crop=" + scaledW + "x" + scaledH + " alpha=0");
        } catch (Throwable err) {
            log("initGeometry err " + err);
        } finally {
            if (t != null) {
                try {
                    t.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 延迟创建：模块被 LSPosed 加载时主线程 Looper 可能还没准备好（getMainLooper()==null）。 */
    static Handler ui() {
        Handler h = sUiHandler;
        if (h == null) {
            synchronized (HookV14E.class) {
                if (sUiHandler == null) sUiHandler = new Handler(Looper.getMainLooper());
                h = sUiHandler;
            }
        }
        return h;
    }

    static void runOnUi(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run();
        } else {
            ui().post(r);
        }
    }

    static void rememberScreenRect() {
        try {
            Context c = appCtx();
            if (c == null) return;
            WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) {
                sScreenRect = new Rect(wm.getCurrentWindowMetrics().getBounds());
                log("screen rect=" + sScreenRect.toShortString());
            }
        } catch (Throwable t) {
            log("rememberScreenRect err " + t);
        }
    }

    static Rect resolveScreenRect(View card) {
        rememberScreenRect();
        Rect sr = sScreenRect;
        if (sr != null && sr.width() > 0 && sr.height() > 0) {
            return new Rect(0, 0, sr.width(), sr.height());
        }
        if (card != null) {
            try {
                View root = card.getRootView();
                if (root != null && root.getWidth() > 0 && root.getHeight() > 0) {
                    return new Rect(0, 0, root.getWidth(), root.getHeight());
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            android.util.DisplayMetrics dm = android.content.res.Resources.getSystem().getDisplayMetrics();
            if (dm != null && dm.widthPixels > 0 && dm.heightPixels > 0) {
                return new Rect(0, 0, dm.widthPixels, dm.heightPixels);
            }
        } catch (Throwable ignored) {
        }
        return new Rect(0, 0, 1220, 2656);
    }

    static void scheduleDestroy(final SurfaceControl sc, long delay) {
        if (sc == null) return;
        ui().postDelayed(new Runnable() {
            @Override
            public void run() {
                destroySurfaceNow(sc);
            }
        }, delay);
    }

    static void destroySurfaceNow(SurfaceControl sc) {
        if (sc == null) return;
        boolean existed;
        synchronized (sSurfaces) {
            existed = sSurfaces.remove(sc);
        }
        if (sc.isValid()) {
            SurfaceControl.Transaction t = null;
            try {
                t = new SurfaceControl.Transaction();
                txn(t, "hide", new Class<?>[]{SurfaceControl.class}, sc);
                txn(t, "setAlpha", new Class<?>[]{SurfaceControl.class, float.class}, sc, 0f);
                txn(t, "reparent", new Class<?>[]{SurfaceControl.class, SurfaceControl.class},
                        sc, (SurfaceControl) null);
                txn(t, "remove", new Class<?>[]{SurfaceControl.class}, sc);
                t.apply();
            } catch (Throwable ignored) {
            } finally {
                if (t != null) {
                    try {
                        t.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        try {
            if (sc.isValid()) sc.release();
            if (sActiveSurface == sc) sActiveSurface = null;
            if (existed) log("surface removed+released");
        } catch (Throwable ignored) {
        }
    }

    /** 打开动画完成后隐藏图层（保留缓冲区供退出复用）并恢复原卡片，不销毁 surface。 */
    static void scheduleOpenCleanup(final SurfaceControl sc, final CbBinder binder, long delay) {
        ui().postDelayed(new Runnable() {
            @Override
            public void run() {
                if (sActiveSurface != sc) return;
                if (binder != null && (binder.closeRequested || binder.openFinished)) return;
                setSurfaceShown(sc, false);
                if (binder != null) binder.surfaceHiddenAfterOpen = true;
                restoreSourceCard(binder != null ? binder.cardView : null);
                log("open cleanup: surface hidden (buffer kept) + card restored");
            }
        }, delay);
    }

    static void scheduleHideSourceCard(final View targetCard, final CbBinder binder, long delayMs) {
        if (delayMs < 0) return;
        if (delayMs == 0) {
            runOnUi(new Runnable() {
                @Override
                public void run() {
                    if (binder != null && (binder.openFinished || binder.closeRequested)) return;
                    hideSourceCard(targetCard);
                    scheduleRestoreSourceCard(targetCard, 2500L);
                }
            });
            return;
        }
        final int seq = sHideSeq.incrementAndGet();
        ui().postDelayed(new Runnable() {
            @Override
            public void run() {
                if (sHideSeq.get() != seq) return;
                if (binder != null && (binder.openFinished || binder.closeRequested)) return;
                hideSourceCard(targetCard);
                scheduleRestoreSourceCard(targetCard, 2500L);
            }
        }, delayMs);
    }

    /** 退出结束时恢复真卡片并将隐藏 element surface 的事务挂到下一次 VRI 绘制帧上原子提交（支持多卡片并发隐藏）。 */
    static void restoreCardAndHideSurfaceOnDraw(final View fallbackCard, final SurfaceControl sc) {
        runOnUi(new Runnable() {
            @Override
            public void run() {
                final View card = (fallbackCard != null) ? fallbackCard : sHiddenCard;
                if (card != null) {
                    synchronized (sHiddenCardSeqs) {
                        sHiddenCardSeqs.remove(card);
                    }
                }
                if (sHiddenCard == card || fallbackCard == null) {
                    sHiddenCard = null;
                    sHiddenCardAlpha = 1f;
                }
                if (card != null) {
                    try {
                        card.setAlpha(1f);
                        card.invalidate();
                        View root = card.getRootView();
                        if (root != null) root.invalidate();
                    } catch (Throwable t) {
                        log("close restore card err " + t);
                    }
                }
                if (sc == null || !sc.isValid()) return;
                Object vri = viewRootImplOf(card);
                boolean canSync = vri != null && card != null && card.isAttachedToWindow()
                        && card.getWindowVisibility() == View.VISIBLE;
                if (canSync) {
                    boolean synced = false;
                    SurfaceControl.Transaction hideTx = null;
                    try {
                        hideTx = new SurfaceControl.Transaction();
                        txn(hideTx, "hide", new Class<?>[]{SurfaceControl.class}, sc);
                        txn(hideTx, "setAlpha", new Class<?>[]{SurfaceControl.class, float.class}, sc, 0f);
                        Object ok = XposedHelpers.callMethod(vri, "applyTransactionOnDraw", hideTx);
                        synced = Boolean.TRUE.equals(ok);
                    } catch (Throwable t) {
                        log("applyTransactionOnDraw err " + t);
                    } finally {
                        if (hideTx != null) {
                            try {
                                hideTx.close();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    if (synced) {
                        log("close finish: card restored + surface hide synced via applyTransactionOnDraw");
                    } else {
                        setSurfaceShown(sc, false);
                        log("close finish: card restored + applyTransactionOnDraw false fallback");
                    }
                } else {
                    ui().postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            setSurfaceShown(sc, false);
                        }
                    }, 48L);
                    log("close finish: card restored + delayed surface hide fallback");
                }
            }
        });
    }

    /** Keep the real source card/icon hidden without disturbing other concurrently animating cards. */
    static void hideSourceCard(final View targetCard) {
        runOnUi(new Runnable() {
            @Override
            public void run() {
                final View card = targetCard != null ? targetCard : sCard;
                if (card == null) return;
                try {
                    int seq = sHideSeq.incrementAndGet();
                    synchronized (sHiddenCardSeqs) {
                        sHiddenCardSeqs.put(card, Integer.valueOf(seq));
                    }
                    sHiddenCard = card;
                    sHiddenCardAlpha = card.getAlpha();
                    card.setAlpha(0f);
                    log("source card hidden class=" + card.getClass().getName());
                } catch (Throwable t) {
                    log("source card hide err " + t);
                }
            }
        });
    }

    static void scheduleRestoreSourceCard(final View targetCard, long delay) {
        final View card = targetCard != null ? targetCard : sCard;
        final int expectedSeq;
        synchronized (sHiddenCardSeqs) {
            Integer v = card != null ? sHiddenCardSeqs.get(card) : null;
            expectedSeq = v != null ? v.intValue() : sHideSeq.get();
        }
        ui().postDelayed(new Runnable() {
            @Override
            public void run() {
                if (card == null) return;
                synchronized (sHiddenCardSeqs) {
                    Integer cur = sHiddenCardSeqs.get(card);
                    if (cur == null || cur.intValue() != expectedSeq) return;
                }
                restoreSourceCard(card);
            }
        }, delay);
    }

    static void restoreSourceCard() {
        restoreSourceCard(null);
    }

    /** 恢复指定卡片（fallbackCard != null 时仅恢复该卡片；null 时恢复所有隐藏卡片）。 */
    static void restoreSourceCard(final View fallbackCard) {
        runOnUi(new Runnable() {
            @Override
            public void run() {
                if (fallbackCard != null) {
                    synchronized (sHiddenCardSeqs) {
                        sHiddenCardSeqs.remove(fallbackCard);
                    }
                    if (sHiddenCard == fallbackCard) {
                        sHiddenCard = null;
                        sHiddenCardAlpha = 1f;
                    }
                    try {
                        fallbackCard.setAlpha(1f);
                        fallbackCard.invalidate();
                        log("source card restored alpha=1");
                    } catch (Throwable t) {
                        log("source card restore err " + t);
                    }
                    return;
                }
                List<View> all;
                synchronized (sHiddenCardSeqs) {
                    all = new ArrayList<>(sHiddenCardSeqs.keySet());
                    sHiddenCardSeqs.clear();
                }
                if (sHiddenCard != null && !all.contains(sHiddenCard)) all.add(sHiddenCard);
                sHiddenCard = null;
                sHiddenCardAlpha = 1f;
                for (View card : all) {
                    if (card == null) continue;
                    try {
                        card.setAlpha(1f);
                        card.invalidate();
                    } catch (Throwable t) {
                        log("source card restore err " + t);
                    }
                }
                if (!all.isEmpty()) log("source cards restored count=" + all.size());
            }
        });
    }

    static Object makeUpdateCallback(final CbBinder binder) {
        try {
            Class<?> cbCls = Class.forName("android.app.ISurfaceInfoUpdateCallback");
            return Proxy.newProxyInstance(HookV14E.class.getClassLoader(), new Class<?>[]{cbCls},
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if ("asBinder".equals(method.getName())) return binder;
                            if ("updateSurfaceInfo".equals(method.getName()) && args != null && args.length > 1) {
                                try {
                                    return binder.fillInfo(args[0], args[1]);
                                } catch (Throwable ignored) {
                                }
                            }
                            log("CB proxy " + method.getName());
                            return null;
                        }
                    });
        } catch (Throwable t) {
            log("makeUpdateCallback err " + t);
            return null;
        }
    }

    /**
     * ISurfaceInfoUpdateCallback 事务码（framework 实测）：
     *   1 = updateSurfaceInfo(String pkg, ElementSurfaceInfo info)  —— 回程时由它决定「回到哪」
     *   2 = onTransitionFinish()
     *   3 = animationStart()
     * 回程动画的终点矩形/圆角就是 code=1 回写的 ElementSurfaceInfo。
     */
    static final class CbBinder extends Binder {
        final Rect rect;
        final float radius;
        final SurfaceControl surface;
        final View cardView;
        volatile boolean closeRequested;
        volatile boolean openFinished;
        volatile boolean surfaceHiddenAfterOpen;
        volatile boolean closeInterrupted;

        CbBinder(Rect r, float rad, SurfaceControl sc, View card) {
            rect = r != null ? new Rect(r) : new Rect(0, 0, 1, 1);
            radius = rad;
            surface = sc;
            cardView = card;
        }

        void refreshTargetRect() {
            if (cardView == null) return;
            try {
                if (!cardView.isAttachedToWindow()) return;
                Rect latest = boundsOf(cardView);
                if (latest != null && latest.width() > 0 && latest.height() > 0) {
                    int dw = Math.abs(latest.width() - rect.width());
                    int dh = Math.abs(latest.height() - rect.height());
                    if (dw <= Math.max(4, rect.width() / 4) && dh <= Math.max(4, rect.height() / 4)) {
                        rect.set(latest);
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        Object fillInfo(Object pkg, Object info) {
            Rect out = new Rect(rect);
            log("CB updateSurfaceInfo pkg=" + pkg + " -> rect=" + out.toShortString()
                    + " radius=" + radius);
            try {
                Class<?> infoCls = Class.forName("android.app.ElementSurfaceTransition$ElementSurfaceInfo");
                infoCls.getMethod("setRect", Rect.class).invoke(info, out);
                infoCls.getMethod("setRoundCorner", float.class).invoke(info, radius);
                infoCls.getMethod("setUseElement", boolean.class).invoke(info, true);
            } catch (Throwable t) {
                log("CB fillInfo err " + t);
            }
            return info;
        }

        @Override
        public boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            try {
                if (code == 1) {
                    closeRequested = true;
                    closeInterrupted = false;
                    if (surface != null) {
                        synchronized (sProtectedCloseSurfaces) {
                            sProtectedCloseSurfaces.add(surface);
                        }
                    }
                    sActiveCloseBinder = this;
                    sCloseAnimActive = true;
                    sCloseAnimAt = SystemClock.uptimeMillis();
                    sElementCallbackStarted = true;
                    data.enforceInterface("android.app.ISurfaceInfoUpdateCallback");
                    String pkg = data.readString();
                    try {
                        data.enforceNoDataAvail();
                    } catch (Throwable ignored) {
                    }
                    if (surfaceHiddenAfterOpen) {
                        surfaceHiddenAfterOpen = false;
                        prepareSurfaceForClose(surface);
                    }
                    refreshTargetRect();
                    final View targetCard = cardView != null ? cardView : sCard;
                    hideSourceCard(targetCard);
                    runOnUi(new Runnable() {
                        @Override
                        public void run() {
                            scheduleRestoreSourceCard(targetCard, 2500L);
                        }
                    });
                    Class<?> infoCls = Class.forName("android.app.ElementSurfaceTransition$ElementSurfaceInfo");
                    Object info = infoCls.getConstructor().newInstance();
                    fillInfo(pkg, info);
                    if (reply != null) {
                        reply.writeNoException();
                        reply.writeTypedObject((Parcelable) info, 0);
                    }
                    return true;
                }
                if (code == 2) {
                    log("CB onTransitionFinish close=" + closeRequested
                            + " interrupted=" + closeInterrupted);
                    final View targetCard = cardView != null ? cardView : sCard;
                    if (closeRequested) {
                        closeRequested = false;
                        if (surface != null) {
                            synchronized (sProtectedCloseSurfaces) {
                                sProtectedCloseSurfaces.remove(surface);
                            }
                        }
                        if (sActiveCloseBinder == this) {
                            sActiveCloseBinder = null;
                            sCloseAnimActive = false;
                        }
                        final boolean superseded = (sActiveSurface != null && sActiveSurface != surface);
                        if (!closeInterrupted) {
                            restoreCardAndHideSurfaceOnDraw(targetCard, surface);
                            final CbBinder self = this;
                            ui().postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    if (!self.closeRequested) {
                                        setSurfaceShown(surface, false);
                                        if (superseded) {
                                            destroySurfaceNow(surface);
                                        }
                                    }
                                }
                            }, 220L);
                        }
                        surfaceHiddenAfterOpen = true;
                    } else {
                        openFinished = true;
                        if (sActiveSurface == null || sActiveSurface == surface) {
                            restoreSourceCard(targetCard);
                        }
                        setSurfaceShown(surface, false);
                        surfaceHiddenAfterOpen = true;
                    }
                    if (reply != null) reply.writeNoException();
                    return true;
                }
                if (code == 3) {
                    log("CB animationStart close=" + closeRequested
                            + " interrupted=" + closeInterrupted);
                    sElementCallbackStarted = true;
                    final View targetCard = cardView != null ? cardView : sCard;
                    if (closeRequested) {
                        if (!closeInterrupted) {
                            sActiveCloseBinder = this;
                            sCloseAnimActive = true;
                            sCloseAnimAt = SystemClock.uptimeMillis();
                            hideSourceCard(targetCard);
                            runOnUi(new Runnable() {
                                @Override
                                public void run() {
                                    scheduleRestoreSourceCard(targetCard, 2500L);
                                }
                            });
                        }
                    } else {
                        scheduleHideSourceCard(targetCard, this, OPEN_HIDE_DELAY_MS);
                    }
                    return true;
                }
            } catch (Throwable t) {
                log("CbBinder err " + Log.getStackTraceString(t));
            }
            return super.onTransact(code, data, reply, flags);
        }
    }

    static void prepareSurfaceForClose(SurfaceControl sc) {
        if (sc == null || !sc.isValid()) return;
        SurfaceControl.Transaction t = null;
        try {
            t = new SurfaceControl.Transaction();
            txn(t, "setAlpha", new Class<?>[]{SurfaceControl.class, float.class}, sc, 0f);
            txn(t, "show", new Class<?>[]{SurfaceControl.class}, sc);
            t.apply();
            log("prepareSurfaceForClose shown alpha=0");
        } catch (Throwable tErr) {
            log("prepareSurfaceForClose err " + tErr);
        } finally {
            if (t != null) {
                try {
                    t.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static void setSurfaceShown(SurfaceControl sc, boolean shown) {
        if (sc == null || !sc.isValid()) return;
        SurfaceControl.Transaction t = null;
        try {
            t = new SurfaceControl.Transaction();
            if (shown) {
                txn(t, "show", new Class<?>[]{SurfaceControl.class}, sc);
                txn(t, "setAlpha", new Class<?>[]{SurfaceControl.class, float.class}, sc, 1f);
            } else {
                txn(t, "hide", new Class<?>[]{SurfaceControl.class}, sc);
                txn(t, "setAlpha", new Class<?>[]{SurfaceControl.class, float.class}, sc, 0f);
            }
            t.apply();
        } catch (Throwable tErr) {
            log("setSurfaceShown err " + tErr);
        } finally {
            if (t != null) {
                try {
                    t.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static void hideNow(final SurfaceControl sc) {
        if (sc == null) return;
        clearSurfaceContent(sc);
        setSurfaceShown(sc, false);
        log("element surface hidden+cleared");
    }

    /** 把 surface 的缓冲区清成透明：即使图层被系统 reparent 后留住，也不会显示任何残留画面。 */
    static void clearSurfaceContent(SurfaceControl sc) {
        if (sc == null || !sc.isValid()) return;
        Surface s = null;
        try {
            s = (Surface) Surface.class.getConstructor(SurfaceControl.class).newInstance(sc);
            Canvas c = s.lockCanvas(null);
            if (c != null) {
                c.drawColor(0, android.graphics.PorterDuff.Mode.CLEAR);
            }
            s.unlockCanvasAndPost(c);
        } catch (Throwable t) {
            log("clearSurfaceContent err " + t);
        } finally {
            if (s != null) {
                try {
                    s.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 新一轮注入开始前，只回收未在活跃关闭动画中的旧 surface，保留正在并发缩回的上一轮 surface。 */
    static void releaseIdleSurfaces() {
        List<SurfaceControl> toDestroy = new ArrayList<>();
        synchronized (sSurfaces) {
            synchronized (sProtectedCloseSurfaces) {
                for (SurfaceControl sc : sSurfaces) {
                    if (!sProtectedCloseSurfaces.contains(sc)) {
                        toDestroy.add(sc);
                    }
                }
            }
        }
        for (SurfaceControl sc : toDestroy) {
            destroySurfaceNow(sc);
        }
    }

    /** 全量清理（热重载用）：回收全部 element surface。 */
    static void releaseAllSurfaces() {
        List<SurfaceControl> copy;
        synchronized (sSurfaces) {
            copy = new ArrayList<>(sSurfaces);
        }
        for (SurfaceControl sc : copy) {
            destroySurfaceNow(sc);
        }
        synchronized (sSurfaces) {
            sSurfaces.clear();
        }
        synchronized (sProtectedCloseSurfaces) {
            sProtectedCloseSurfaces.clear();
        }
        sActiveSurface = null;
        sElementCallbackStarted = false;
        sCloseAnimActive = false;
        sActiveCloseBinder = null;
        sJustRestoredCard = null;
        sJustRestoredDownTime = -1L;
        restoreSourceCard();
    }

    // ── 卡片识别 ──

    static float densityOf(View v) {
        try {
            if (v != null && v.getResources() != null && v.getResources().getDisplayMetrics() != null) {
                float d = v.getResources().getDisplayMetrics().density;
                if (d > 0f) return d;
            }
        } catch (Throwable ignored) {
        }
        return 3f;
    }

    static Rect boundsOf(View v) {
        if (v == null) return null;
        try {
            Object o = XposedHelpers.callMethod(v, "getBoundsOnScreen");
            if (o instanceof Rect) {
                Rect r = new Rect((Rect) o);
                if (r.width() > 0 && r.height() > 0) return r;
            }
        } catch (Throwable ignored) {
        }
        try {
            int w = v.getWidth();
            int h = v.getHeight();
            if (w > 0 && h > 0) {
                int[] loc = new int[2];
                v.getLocationOnScreen(loc);
                return new Rect(loc[0], loc[1], loc[0] + w, loc[1] + h);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static float radiusOf(View v) {
        try {
            Object o = XposedHelpers.callMethod(v, "getClipRoundCornerRadius");
            if (o instanceof Float) return (Float) o;
            if (o instanceof Integer) return ((Integer) o).floatValue();
        } catch (Throwable ignored) {
        }
        return -1f;
    }

    static float radiusOf(View v, Rect r) {
        float rad = radiusOf(v);
        if (rad > 0f) return rad;
        if (isSearchHost() && r != null && r.width() > 0 && r.height() > 0) {
            if (isLikelySearchIcon(v, r)) {
                return Math.min(r.width(), r.height()) * 0.23f;
            }
            return Math.min(Math.min(r.width(), r.height()) * 0.2f, 20f * densityOf(v));
        }
        return rad;
    }

    static View findLaunchSource(View v, int depth) {
        if (isSearchHost()) {
            return findSearchTarget(v);
        }
        return findCard(v, depth);
    }

    static int sampleIconBgColor(Bitmap bmp) {
        if (bmp == null) return 0;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 4 || h <= 4) return 0;
        int[] ys = new int[]{h * 78 / 100, h * 84 / 100, h * 22 / 100};
        int[] xs = new int[]{w * 20 / 100, w * 35 / 100, w * 50 / 100, w * 65 / 100, w * 80 / 100};
        List<Integer> valid = new ArrayList<>();
        for (int y : ys) {
            int cy = Math.min(h - 1, Math.max(0, y));
            for (int x : xs) {
                int cx = Math.min(w - 1, Math.max(0, x));
                int px = bmp.getPixel(cx, cy);
                if ((px >>> 24) >= 220) {
                    valid.add(px | 0xFF000000);
                }
            }
        }
        if (valid.isEmpty()) return sampleBottomEdgeBgColor(bmp);
        java.util.Collections.sort(valid, new java.util.Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                int la = 299 * ((a >> 16) & 0xFF) + 587 * ((a >> 8) & 0xFF) + 114 * (a & 0xFF);
                int lb = 299 * ((b >> 16) & 0xFF) + 587 * ((b >> 8) & 0xFF) + 114 * (b & 0xFF);
                return Integer.compare(la, lb);
            }
        });
        return valid.get(valid.size() / 2);
    }

    static Rect findOpaqueContentRect(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int minX = w, minY = h, maxX = -1, maxY = -1;
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            bmp.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                if ((row[x] >>> 24) >= 32) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX <= minX || maxY <= minY) {
            return new Rect(0, 0, w, h);
        }
        int cw = maxX - minX + 1;
        int ch = maxY - minY + 1;
        if (cw < w / 2 || ch < h / 2) {
            return new Rect(0, 0, w, h);
        }
        // 微裁 1px 透明抗锯齿边，避免与底色拼接处出现细线
        int trim = (cw > 16 && ch > 16) ? 1 : 0;
        return new Rect(minX + trim, minY + trim, maxX + 1 - trim, maxY + 1 - trim);
    }

    static String idNameOf(View v) {
        if (v == null) return "";
        int id = v.getId();
        if (id == View.NO_ID || id == 0) return "";
        try {
            String name = v.getResources().getResourceEntryName(id);
            return name != null ? name.toLowerCase() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    static boolean isDecorativeBgDrawable(android.graphics.drawable.Drawable dr) {
        if (dr == null) return true;
        android.graphics.drawable.Drawable cur = dr.getCurrent();
        if (cur != null) dr = cur;
        String dcn = dr.getClass().getName();
        return dcn.contains("ColorDrawable")
                || dcn.contains("GradientDrawable")
                || dcn.contains("ShapeDrawable")
                || dcn.contains("RippleDrawable")
                || dcn.contains("PaintDrawable")
                || dcn.contains("InsetDrawable");
    }

    static boolean isLikelySearchIcon(View v, Rect r) {
        if (v == null || v instanceof ViewGroup || v.getVisibility() != View.VISIBLE) return false;
        if (r == null) r = boundsOf(v);
        if (r == null || r.width() <= 0 || r.height() <= 0) return false;
        float d = densityOf(v);
        float minPx = 34f * d;
        float maxPx = 84f * d;
        int w = r.width();
        int h = r.height();
        if (w < minPx || h < minPx || w > maxPx || h > maxPx) return false;
        float ratio = w / (float) h;
        if (ratio < 0.85f || ratio > 1.18f) return false;
        String idName = idNameOf(v);
        if (idName.contains("bg") || idName.contains("background") || idName.contains("highlight")
                || idName.contains("border") || idName.contains("stroke") || idName.contains("mask")
                || idName.contains("focus") || idName.contains("select") || idName.contains("indicator")) {
            return false;
        }
        if (v instanceof ImageView) {
            android.graphics.drawable.Drawable dr = ((ImageView) v).getDrawable();
            if (isDecorativeBgDrawable(dr)) return false;
            return true;
        }
        String cn = v.getClass().getName();
        return cn.contains("RecentAppIcon") || cn.contains("GameBoxIcon")
                || cn.contains("RoundImageView") || cn.contains("AppIcon");
    }

    static int scoreSearchIcon(View v, Rect r) {
        if (!isLikelySearchIcon(v, r)) return -1;
        float d = densityOf(v);
        int score = 100;
        String cn = v.getClass().getName();
        if (cn.contains("RecentAppIcon") || cn.contains("GameBoxIcon")) score += 1000;
        else if (cn.contains("RoundImageView") || cn.contains("AppIcon")) score += 600;
        String idName = idNameOf(v);
        if (idName.contains("icon") || idName.contains("logo")) score += 800;
        float ideal = 56f * d;
        float avg = (r.width() + r.height()) * 0.5f;
        score -= Math.round(Math.abs(avg - ideal) / Math.max(1f, d));
        // 正方形越标准分越高
        score -= Math.round(Math.abs(r.width() - r.height()) * 2f / Math.max(1f, d));
        return score;
    }

    static View findBestIconInSubtree(View root, int maxDepth) {
        View[] best = new View[1];
        int[] bestScore = new int[]{-1};
        collectBestIcon(root, 0, maxDepth, best, bestScore);
        return best[0];
    }

    private static void collectBestIcon(View v, int depth, int maxDepth, View[] best, int[] bestScore) {
        if (v == null || v.getVisibility() != View.VISIBLE || depth > maxDepth) return;
        Rect r = boundsOf(v);
        int sc = scoreSearchIcon(v, r);
        if (sc > bestScore[0]) {
            bestScore[0] = sc;
            best[0] = v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            int n = Math.min(vg.getChildCount(), 24);
            for (int i = 0; i < n; i++) {
                collectBestIcon(vg.getChildAt(i), depth + 1, maxDepth, best, bestScore);
            }
        }
    }

    static View findSearchTarget(View v) {
        if (v == null) return null;
        int rootWidth = 0;
        int rootHeight = 0;
        try {
            View root = v.getRootView();
            if (root != null) {
                rootWidth = root.getWidth();
                rootHeight = root.getHeight();
            }
        } catch (Throwable ignored) {
        }
        float d = densityOf(v);
        // 1) 直接点在叶节点 App 图标上
        Rect selfR = boundsOf(v);
        if (isLikelySearchIcon(v, selfR)) return v;
        // 2) 点在网格单元/高亮框/列表项的文字或按钮上：仅在单个条目容器内查找图标，绝不跨到整个列表或全屏
        View cur = v;
        for (int i = 0; cur != null && i <= 6; i++) {
            Rect r = boundsOf(cur);
            if (r != null && r.width() > 0 && r.height() > 0) {
                boolean singleGridCell = (rootWidth <= 0 || r.width() < rootWidth * 0.35f)
                        && (rootHeight <= 0 || r.height() < rootHeight * 0.22f);
                boolean singleListRow = r.height() <= 170f * d
                        && (rootHeight <= 0 || r.height() < rootHeight * 0.25f);
                if (singleGridCell || singleListRow) {
                    View icon = findBestIconInSubtree(cur, 5);
                    if (icon != null) return icon;
                } else if (i > 0) {
                    break;
                }
            }
            Object p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        // 找不到有效 App 图标（如纯文字搜索建议/普通卡片）时返回 null，不接管动画
        return null;
    }

    private static final java.util.HashMap<String, Boolean> sCardCache = new java.util.HashMap<>();

    static boolean isCard(View v) {
        String cn = v.getClass().getName();
        Boolean c = sCardCache.get(cn);
        if (c != null) return c;
        boolean ok;
        try {
            v.getClass().getMethod("getBoundsOnScreen");
            ok = true;
        } catch (Throwable t) {
            ok = false;
        }
        sCardCache.put(cn, ok);
        return ok;
    }

    static View findCard(View v, int depth) {
        View cur = v;
        View best = null;
        long bestArea = -1L;
        int rootWidth = 0;
        int rootHeight = 0;
        try {
            View root = v != null ? v.getRootView() : null;
            if (root != null) {
                rootWidth = root.getWidth();
                rootHeight = root.getHeight();
            }
        } catch (Throwable ignored) {
        }
        for (int i = 0; cur != null && i < depth; i++) {
            if (isCard(cur)) {
                Rect r = boundsOf(cur);
                if (r != null && r.width() > 0 && r.height() > 0) {
                    boolean notPage = rootWidth <= 0 || rootHeight <= 0
                            || (r.width() < rootWidth * 0.96f && r.height() < rootHeight * 0.75f);
                    long area = (long) r.width() * r.height();
                    if (notPage && area > bestArea) {
                        best = cur;
                        bestArea = area;
                    }
                }
            }
            Object p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        return best != null ? best : v;
    }

    // ═════════════════════════════════════════════════════════════════════════════
    // 2) system_server
    // ═════════════════════════════════════════════════════════════════════════════

    /** leash(SurfaceControl) -> 卡片矩形/圆角。关闭转场时系统不会自己填 endAbsBounds，需要用它补。 */
    static final java.util.IdentityHashMap<Object, Object[]> sLeashGeom = new java.util.IdentityHashMap<>();
    static final java.util.WeakHashMap<Object, Object[]> sRescueByTransition = new java.util.WeakHashMap<>();
    static final java.util.WeakHashMap<Object, SurfaceControl> sOpenElementLeashByTransition = new java.util.WeakHashMap<>();
    static final java.util.WeakHashMap<Object, Object[]> sCloseElementInfoByTransition = new java.util.WeakHashMap<>();
    static volatile Handler sSsBgHandler;
    static volatile ClassLoader sWmLoader;
    static volatile boolean sLoggedTrustedOk;

    static Handler ssHandler() {
        Handler h = sSsBgHandler;
        if (h == null) {
            synchronized (HookV14E.class) {
                if (sSsBgHandler == null) {
                    HandlerThread ht = new HandlerThread("PaV14E-SS");
                    ht.setDaemon(true);
                    ht.start();
                    sSsBgHandler = new Handler(ht.getLooper());
                }
                h = sSsBgHandler;
            }
        }
        return h;
    }

    static void markTrustedOverlay(SurfaceControl leash, Object txOrNull, String tag) {
        if (leash == null || !leash.isValid()) return;
        SurfaceControl.Transaction ownTx = null;
        try {
            SurfaceControl.Transaction tx = (txOrNull instanceof SurfaceControl.Transaction)
                    ? (SurfaceControl.Transaction) txOrNull
                    : (ownTx = new SurfaceControl.Transaction());
            txn(tx, "setTrustedOverlay", new Class<?>[]{SurfaceControl.class, boolean.class},
                    leash, Boolean.TRUE);
            ClassLoader wl = sWmLoader;
            if (wl != null) {
                try {
                    Class<?> imCls = Class.forName("com.android.server.wm.InputMonitor", false, wl);
                    XposedHelpers.callStaticMethod(imCls, "setTrustedOverlayInputInfo",
                            leash, tx, Integer.valueOf(0), "pa14e_el");
                } catch (Throwable ignored) {
                }
            }
            if (ownTx != null) {
                ownTx.apply();
            }
            if (!sLoggedTrustedOk) {
                sLoggedTrustedOk = true;
                log(tag + ": setTrustedOverlay ok leash=" + leash);
            }
        } catch (Throwable t) {
            log(tag + " setTrustedOverlay err " + t);
        } finally {
            if (ownTx != null) {
                try {
                    ownTx.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static void ssHideSurfaceOnly(SurfaceControl sc, String tag) {
        if (sc == null || !sc.isValid()) return;
        SurfaceControl.Transaction t = null;
        try {
            t = new SurfaceControl.Transaction();
            txn(t, "hide", new Class<?>[]{SurfaceControl.class}, sc);
            txn(t, "setAlpha", new Class<?>[]{SurfaceControl.class, float.class}, sc, 0f);
            t.apply();
            if (tag != null) log(tag + " leash=" + sc);
        } catch (Throwable err) {
            log((tag != null ? tag : "ssHide") + " err " + err);
        } finally {
            if (t != null) {
                try {
                    t.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static void ssHideAndDetachInTx(SurfaceControl sc, Object txOrNull) {
        if (sc == null || !sc.isValid() || !(txOrNull instanceof SurfaceControl.Transaction)) return;
        txn(txOrNull, "hide", new Class<?>[]{SurfaceControl.class}, sc);
        txn(txOrNull, "setAlpha", new Class<?>[]{SurfaceControl.class, float.class}, sc, 0f);
        txn(txOrNull, "reparent", new Class<?>[]{SurfaceControl.class, SurfaceControl.class},
                sc, (SurfaceControl) null);
    }

    static void ssHideAndDetach(SurfaceControl sc, String tag) {
        if (sc == null || !sc.isValid()) return;
        SurfaceControl.Transaction t = null;
        try {
            t = new SurfaceControl.Transaction();
            txn(t, "hide", new Class<?>[]{SurfaceControl.class}, sc);
            txn(t, "setAlpha", new Class<?>[]{SurfaceControl.class, float.class}, sc, 0f);
            txn(t, "reparent", new Class<?>[]{SurfaceControl.class, SurfaceControl.class},
                    sc, (SurfaceControl) null);
            t.apply();
            if (tag != null) log(tag + " leash=" + sc);
        } catch (Throwable err) {
            log((tag != null ? tag : "ssHideDetach") + " err " + err);
        } finally {
            if (t != null) {
                try {
                    t.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static void updatePendingRescueForGesture(int st) {
        try {
            Object tr = sPaCloseTransition;
            Object tStub = null;
            if (tr != null) {
                try {
                    tStub = XposedHelpers.getObjectField(tr, "mTransitionStub");
                } catch (Throwable ignored) {
                }
            }
            if (st == 1 || st == 5) {
                if (tStub == null) return;
                Object playingRecent = null;
                SurfaceControl leash = null;
                SurfaceControl wl = null;
                synchronized (sRescueByTransition) {
                    Object[] entry = sRescueByTransition.get(tStub);
                    if (entry != null && entry.length >= 4 && !Boolean.TRUE.equals(entry[3])) {
                        entry[3] = Boolean.TRUE;
                        playingRecent = entry[0];
                        leash = (entry[1] instanceof SurfaceControl) ? (SurfaceControl) entry[1] : null;
                        wl = (entry[2] instanceof SurfaceControl) ? (SurfaceControl) entry[2] : null;
                    }
                }
                if (playingRecent != null && leash != null && leash.isValid()) {
                    Object finishT = null;
                    try {
                        finishT = XposedHelpers.getObjectField(playingRecent, "mFinishTransaction");
                    } catch (Throwable ignored) {
                    }
                    if (finishT instanceof SurfaceControl.Transaction) {
                        rescueLeashToWindowingLayer(leash, finishT, wl, true,
                                "SS gestureToHome finishT rescue");
                    }
                }
                return;
            }
            if (st == 0 || st == 2 || st == 9) {
                List<Object[]> toCancel = new ArrayList<>();
                synchronized (sRescueByTransition) {
                    if (tStub != null) {
                        Object[] cur = sRescueByTransition.remove(tStub);
                        if (cur != null) toCancel.add(cur);
                    }
                    java.util.Iterator<java.util.Map.Entry<Object, Object[]>> it =
                            sRescueByTransition.entrySet().iterator();
                    while (it.hasNext()) {
                        Object[] entry = it.next().getValue();
                        if (entry != null && entry.length >= 4 && !Boolean.TRUE.equals(entry[3])) {
                            toCancel.add(entry);
                            it.remove();
                        }
                    }
                }
                for (Object[] entry : toCancel) {
                    if (entry == null || entry.length < 2) continue;
                    Object playingRecent = entry[0];
                    SurfaceControl leash = (entry[1] instanceof SurfaceControl)
                            ? (SurfaceControl) entry[1] : null;
                    if (leash == null) continue;
                    Object finishT = null;
                    if (playingRecent != null) {
                        try {
                            finishT = XposedHelpers.getObjectField(playingRecent, "mFinishTransaction");
                        } catch (Throwable ignored) {
                        }
                    }
                    ssHideAndDetachInTx(leash, finishT);
                    ssHideAndDetach(leash, "SS gestureState=" + st + " hide+detach");
                }
            }
        } catch (Throwable t) {
            log("SS updatePendingRescueForGesture err state=" + st + " " + t);
        }
    }

    static void ssCleanupSurface(SurfaceControl sc, String tag) {
        if (sc == null) return;
        synchronized (sLeashGeom) {
            sLeashGeom.remove(sc);
        }
        if (sc.isValid()) {
            SurfaceControl.Transaction t = null;
            try {
                t = new SurfaceControl.Transaction();
                txn(t, "hide", new Class<?>[]{SurfaceControl.class}, sc);
                txn(t, "setAlpha", new Class<?>[]{SurfaceControl.class, float.class}, sc, 0f);
                txn(t, "reparent", new Class<?>[]{SurfaceControl.class, SurfaceControl.class},
                        sc, (SurfaceControl) null);
                txn(t, "remove", new Class<?>[]{SurfaceControl.class}, sc);
                t.apply();
            } catch (Throwable err) {
                log((tag != null ? tag : "ssCleanup") + " err " + err);
            } finally {
                if (t != null) {
                    try {
                        t.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
            try {
                sc.release();
            } catch (Throwable ignored) {
            }
        }
        if (tag != null) log(tag + " leash=" + sc);
    }

    static boolean isPaElementLeash(Object leashObj) {
        if (!(leashObj instanceof SurfaceControl)) return false;
        return geomOf(leashObj) != null || str(leashObj).contains("pa14e_");
    }

    static boolean isLeashInActiveClose(SurfaceControl leash) {
        if (leash == null) return false;
        if (isPaClosePendingValid() || isPaCloseBypassActive()) {
            synchronized (sRescueByTransition) {
                for (Object[] entry : sRescueByTransition.values()) {
                    if (entry != null && entry.length > 1 && entry[1] == leash) return true;
                }
            }
            synchronized (sCloseElementInfoByTransition) {
                for (Object[] ci : sCloseElementInfoByTransition.values()) {
                    if (ci != null && ci.length > 1 && ci[1] == leash) return true;
                }
            }
        }
        return false;
    }

    static SurfaceControl windowingLayerOfTransitionImpl(Object transitionImpl) {
        if (transitionImpl == null) return null;
        try {
            Object ctrl = XposedHelpers.getObjectField(transitionImpl, "mController");
            Object atm = ctrl != null ? XposedHelpers.getObjectField(ctrl, "mAtm") : null;
            Object root = atm != null ? XposedHelpers.getObjectField(atm, "mRootWindowContainer") : null;
            if (root == null) return null;
            Object dc = null;
            try {
                dc = XposedHelpers.callMethod(root, "getTopFocusedDisplayContent");
            } catch (Throwable ignored) {
            }
            if (dc == null) {
                dc = XposedHelpers.callMethod(root, "getDefaultDisplay");
            }
            if (dc != null) {
                Object wl = XposedHelpers.callMethod(dc, "getWindowingLayer");
                if (wl instanceof SurfaceControl) return (SurfaceControl) wl;
            }
        } catch (Throwable t) {
            log("SS windowingLayerOfTransitionImpl err " + t);
        }
        return null;
    }

    static void rescueLeashToWindowingLayer(SurfaceControl leash, Object targetTxOrNull,
                                            SurfaceControl windowingLayer, boolean raiseLayer, String tag) {
        if (leash == null || !leash.isValid() || windowingLayer == null || !windowingLayer.isValid()) {
            return;
        }
        if (targetTxOrNull instanceof SurfaceControl.Transaction) {
            txn(targetTxOrNull, "reparent", new Class<?>[]{SurfaceControl.class, SurfaceControl.class},
                    leash, windowingLayer);
            if (raiseLayer) {
                txn(targetTxOrNull, "setLayer", new Class<?>[]{SurfaceControl.class, int.class},
                        leash, 0x3FFFFFF);
            }
            markTrustedOverlay(leash, targetTxOrNull, tag);
            log(tag + " leash=" + leash);
            return;
        }
        SurfaceControl.Transaction t = null;
        try {
            t = new SurfaceControl.Transaction();
            txn(t, "reparent", new Class<?>[]{SurfaceControl.class, SurfaceControl.class},
                    leash, windowingLayer);
            if (raiseLayer) {
                txn(t, "setLayer", new Class<?>[]{SurfaceControl.class, int.class},
                        leash, 0x3FFFFFF);
            }
            markTrustedOverlay(leash, t, tag);
            t.apply();
            log(tag + " leash=" + leash);
        } catch (Throwable err) {
            log(tag + " err " + err);
        } finally {
            if (t != null) {
                try {
                    t.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static void rememberLeashGeom(Object leash, Object startBounds, Object corner) {
        if (leash == null || !(startBounds instanceof Rect)) return;
        try {
            synchronized (sLeashGeom) {
                sLeashGeom.put(leash, new Object[]{new Rect((Rect) startBounds),
                        corner instanceof Float ? corner : Float.valueOf(0f),
                        Long.valueOf(SystemClock.uptimeMillis())});
            }
            log("SS geom recorded leash=" + leash + " rect=" + startBounds + " corner=" + corner);
        } catch (Throwable t) {
            log("SS geom record err " + t);
        }
    }

    /**
     * 关闭转场修正：system_server 的 updateElementChange 只有 mElementTaskMap 命中时才调
     * updateCloseElementSurfaceInfo 去填 endAbsBounds，而该 map 每次都会 clear()，
     * 所以关闭时 element Change 的 endAbsBounds 会保持 (0,0,0,0)，动画就朝「更小+左上角」收。
     * 这里用 leash 身份找回点击时记录的卡片矩形，补上终点与圆角。
     */
    static void fixClosingElementGeometry(List<?> chs, Object mti, int mf) {
        if (chs == null) return;
        boolean fixedAny = false;
        try {
            for (Object ch : chs) {
                int f = (Integer) XposedHelpers.callMethod(ch, "getFlags");
                if ((f & 0x80000000) == 0) continue;
                int mode = (Integer) XposedHelpers.callMethod(ch, "getMode");
                if (mode != 2 && mode != 4) continue;
                Object eb = XposedHelpers.callMethod(ch, "getEndAbsBounds");
                boolean empty = !(eb instanceof Rect) || ((Rect) eb).isEmpty();
                if (!empty) continue;
                Object leash = XposedHelpers.callMethod(ch, "getLeash");
                Object[] g = geomOf(leash);
                if (g == null) {
                    log("SS close-geom: 没有 leash 记录 leash=" + leash);
                    continue;
                }
                XposedHelpers.callMethod(ch, "setEndAbsBounds", new Rect((Rect) g[0]));
                try {
                    Object mc = XposedHelpers.callMethod(ch, "getMiuiChange");
                    XposedHelpers.callMethod(mc, "setCornerRadius", ((Float) g[1]).floatValue());
                } catch (Throwable ignored) {
                }
                fixedAny = true;
                log("SS close-geom: 修正 end=" + g[0] + " corner=" + g[1]);
            }
            if (fixedAny && (mf & 1) == 0) {
                XposedHelpers.callMethod(mti, "setMiuiFlags", mf | 1);
                log("SS close-geom: miuiFlags 0x" + Integer.toHexString(mf) + " -> 0x"
                        + Integer.toHexString(mf | 1));
            }
        } catch (Throwable t) {
            log("SS close-geom err " + Log.getStackTraceString(t));
        }
    }
    static Object[] geomOf(Object leash) {
        if (leash == null) return null;
        synchronized (sLeashGeom) {
            Object[] g = sLeashGeom.get(leash);
            if (g == null) return null;
            if (SystemClock.uptimeMillis() - ((Long) g[2]).longValue() > 1800000L) {
                sLeashGeom.remove(leash);
                return null;
            }
            return g;
        }
    }
    /** system_server 侧暂存「最近一次 PA 启动携带的 ElementSurfaceTransition」，供 late attach 使用。 */
    static final java.util.HashMap<String, Object[]> sEstStash = new java.util.HashMap<>();
    static final java.util.WeakHashMap<Object, Object> sEstTasks = new java.util.WeakHashMap<>();

    static boolean isPaEst(Object est) {
        if (est == null) return false;
        try {
            return isSupportedHostPkg(str(XposedHelpers.callMethod(est, "getOpeningPkg")));
        } catch (Throwable ignored) {
            return false;
        }
    }

    static SurfaceControl rawEstLeash(Object est) {
        if (est == null) return null;
        try {
            Object sc = XposedHelpers.callMethod(est, "getElementSurface");
            if (sc instanceof SurfaceControl) return (SurfaceControl) sc;
        } catch (Throwable ignored) {
        }
        return null;
    }

    static SurfaceControl validEstLeash(Object est) {
        SurfaceControl sc = rawEstLeash(est);
        return (sc != null && sc.isValid()) ? sc : null;
    }

    static void setTaskEst(Object task, Object est) {
        if (task == null) return;
        try {
            Object stub = XposedHelpers.getObjectField(task, "mTaskStub");
            if (stub != null) {
                XposedHelpers.callMethod(stub, "setElementSurfaceTransition", est);
            }
        } catch (Throwable ignored) {
        }
        synchronized (sEstTasks) {
            if (est != null) {
                sEstTasks.put(task, est);
            } else {
                sEstTasks.remove(task);
            }
        }
    }

    static boolean isLeashInActiveOpen(SurfaceControl leash) {
        if (leash == null) return false;
        synchronized (sOpenElementLeashByTransition) {
            return sOpenElementLeashByTransition.containsValue(leash);
        }
    }

    static boolean isTaskVisibleLockedSafe(Object task) {
        if (task == null) return false;
        Object wms = sWmsInstance;
        Object globalLock = null;
        try {
            if (wms != null) globalLock = XposedHelpers.getObjectField(wms, "mGlobalLock");
        } catch (Throwable ignored) {
        }
        if (globalLock != null) {
            synchronized (globalLock) {
                return isTaskVisibleLocked(task);
            }
        }
        return isTaskVisibleLocked(task);
    }

    static boolean isAnyVisibleTaskUsingEst(Object targetEst, SurfaceControl targetLeash) {
        if (targetEst == null && targetLeash == null) return false;
        List<Object> tasks;
        synchronized (sEstTasks) {
            if (sEstTasks.isEmpty()) return false;
            tasks = new ArrayList<>(sEstTasks.keySet());
        }
        Object wms = sWmsInstance;
        Object globalLock = null;
        try {
            if (wms != null) globalLock = XposedHelpers.getObjectField(wms, "mGlobalLock");
        } catch (Throwable ignored) {
        }
        if (globalLock != null) {
            synchronized (globalLock) {
                return isAnyVisibleTaskUsingEstLocked(tasks, targetEst, targetLeash);
            }
        }
        return isAnyVisibleTaskUsingEstLocked(tasks, targetEst, targetLeash);
    }

    static boolean isAnyVisibleTaskUsingEstLocked(List<Object> tasks, Object targetEst,
                                                  SurfaceControl targetLeash) {
        for (Object t : tasks) {
            if (t == null) continue;
            try {
                Object stub = XposedHelpers.getObjectField(t, "mTaskStub");
                if (stub == null) continue;
                Object cur = XposedHelpers.callMethod(stub, "getElementSurfaceTransition");
                if (cur == null) continue;
                boolean match = (targetEst != null && cur == targetEst)
                        || (targetLeash != null && rawEstLeash(cur) == targetLeash);
                if (match && isTaskVisibleLocked(t)) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    static void clearEstFromAllTasks(Object targetEst, SurfaceControl targetLeash) {
        if (targetEst == null && targetLeash == null) return;
        List<Object> tasks;
        synchronized (sEstTasks) {
            if (sEstTasks.isEmpty()) return;
            tasks = new ArrayList<>(sEstTasks.keySet());
        }
        List<Object> clearedTasks = new ArrayList<>();
        for (Object t : tasks) {
            if (t == null) continue;
            try {
                Object stub = XposedHelpers.getObjectField(t, "mTaskStub");
                if (stub == null) {
                    clearedTasks.add(t);
                    continue;
                }
                Object cur = XposedHelpers.callMethod(stub, "getElementSurfaceTransition");
                if (cur == null) {
                    clearedTasks.add(t);
                    continue;
                }
                boolean match = (targetEst != null && cur == targetEst)
                        || (targetLeash != null && rawEstLeash(cur) == targetLeash);
                if (match) {
                    XposedHelpers.callMethod(stub, "setElementSurfaceTransition", (Object) null);
                    clearedTasks.add(t);
                }
            } catch (Throwable ignored) {
            }
        }
        if (!clearedTasks.isEmpty()) {
            synchronized (sEstTasks) {
                for (Object t : clearedTasks) {
                    sEstTasks.remove(t);
                }
            }
        }
    }

    static void removeStashedEst(String pkg) {
        if (pkg == null) return;
        Object[] prev;
        synchronized (sEstStash) {
            prev = sEstStash.remove(pkg);
        }
        if (prev != null && prev[0] != null) {
            Object prevEst = prev[0];
            SurfaceControl pSc = rawEstLeash(prevEst);
            clearEstFromAllTasks(prevEst, pSc);
            if (pSc != null && !isLeashInActiveClose(pSc) && !isLeashInActiveOpen(pSc)) {
                ssCleanupSurface(pSc, "SS stash cleared non-PA");
            }
            log("SS removeEst pkg=" + pkg);
        }
    }

    static void stashEst(Object est, String openingPkg) {
        try {
            String pkg = str(XposedHelpers.callMethod(est, "getPackageName"));
            if (!isSupportedHostPkg(openingPkg)) {
                removeStashedEst(pkg);
                return;
            }
            SurfaceControl newSc = rawEstLeash(est);
            if (newSc != null && newSc.isValid()) {
                markTrustedOverlay(newSc, null, "SS stashEst");
            }
            long now = SystemClock.uptimeMillis();
            List<Object[]> staleEntries = new ArrayList<>();
            synchronized (sEstStash) {
                Object[] prev = sEstStash.get(pkg);
                if (prev != null && prev[0] != null && prev[0] != est) {
                    SurfaceControl pSc = rawEstLeash(prev[0]);
                    staleEntries.add(new Object[]{prev[0], pSc != newSc ? pSc : null});
                }
                sEstStash.put(pkg, new Object[]{est, Long.valueOf(now)});
                java.util.Iterator<java.util.Map.Entry<String, Object[]>> it =
                        sEstStash.entrySet().iterator();
                while (it.hasNext()) {
                    Object[] v = it.next().getValue();
                    if (now - ((Long) v[1]).longValue() > EST_TTL_MS * 2L) {
                        if (v[0] != null && v[0] != est) {
                            SurfaceControl eSc = rawEstLeash(v[0]);
                            staleEntries.add(new Object[]{v[0], eSc != newSc ? eSc : null});
                        }
                        it.remove();
                    }
                }
            }
            for (Object[] se : staleEntries) {
                Object staleEst = se[0];
                SurfaceControl staleSc = (se[1] instanceof SurfaceControl) ? (SurfaceControl) se[1] : null;
                clearEstFromAllTasks(staleEst, staleSc);
                if (staleSc != null) {
                    if (isLeashInActiveClose(staleSc) || isLeashInActiveOpen(staleSc)) {
                        ssHideAndDetach(staleSc, "SS stash replaced defer");
                    } else {
                        ssCleanupSurface(staleSc, "SS stash replaced");
                    }
                }
            }
            log("SS stash EST pkg=" + pkg + " openingPkg=" + openingPkg);
        } catch (Throwable t) {
            log("SS stash err " + t);
        }
    }

    static Object takeStashedEst(String pkg) {
        return takeStashedEst(pkg, EST_TTL_MS);
    }

    static Object takeStashedEst(String pkg, long maxAgeMs) {
        if (pkg == null) return null;
        Object est = null;
        synchronized (sEstStash) {
            Object[] v = sEstStash.get(pkg);
            if (v == null) return null;
            if (SystemClock.uptimeMillis() - ((Long) v[1]).longValue() > maxAgeMs) {
                if (maxAgeMs >= EST_TTL_MS) {
                    sEstStash.remove(pkg);
                }
                return null;
            }
            est = v[0];
        }
        return validEstLeash(est) != null ? est : null;
    }

    /** Resolve the Task owning an ActivityRecord/TaskFragment/Task container. */
    static Object taskOf(Object container) {
        if (container == null) return null;
        try {
            String n = container.getClass().getName();
            if (n.endsWith(".Task") || n.endsWith(".TaskStub")) return container;
            Object task = XposedHelpers.callMethod(container, "getTask");
            if (task != null) return task;
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Attach the most recent PA element transition before a close Change is built. */
    static boolean attachStashedEst(Object task, String reason) {
        if (task == null) return false;
        try {
            Object stub = XposedHelpers.getObjectField(task, "mTaskStub");
            if (stub == null) return false;
            Object cur = XposedHelpers.callMethod(stub, "getElementSurfaceTransition");
            String pkg = str(XposedHelpers.callMethod(task, "getBasePackageName"));
            if (cur != null) {
                if (!isPaEst(cur)) return true;
                if (validEstLeash(cur) == null) {
                    setTaskEst(task, null);
                    cur = null;
                } else {
                    Object freshEst = takeStashedEst(pkg, OPEN_ATTACH_TTL_MS);
                    if (freshEst != null && freshEst != cur && validEstLeash(freshEst) != null) {
                        setTaskEst(task, freshEst);
                        log("SS restore EST: replaced stale pkg=" + pkg + " reason=" + reason);
                        return true;
                    }
                    synchronized (sEstTasks) {
                        sEstTasks.put(task, cur);
                    }
                    return true;
                }
            }
            Object est = takeStashedEst(pkg);
            if (est == null) {
                log("SS restore EST: no stash pkg=" + pkg + " reason=" + reason);
                return false;
            }
            SurfaceControl sc = validEstLeash(est);
            if (sc == null) {
                log("SS restore EST: invalid surface pkg=" + pkg + " reason=" + reason);
                return false;
            }
            setTaskEst(task, est);
            Object after = XposedHelpers.callMethod(stub, "getElementSurfaceTransition");
            log("SS restore EST: pkg=" + pkg + " attached=" + (after != null)
                    + " reason=" + reason);
            return after != null;
        } catch (Throwable t) {
            log("SS restore EST err reason=" + reason + " " + Log.getStackTraceString(t));
            return false;
        }
    }

    // ── 关闭动画触摸打断状态（system_server）──
    static volatile Object sWmsInstance;
    static volatile IBinder sShellCancelCallback;
    static volatile Object sPaCloseTransition;
    static volatile IBinder sPaCloseTransitionToken;
    static volatile IBinder sPaCloseInterruptedToken;
    static volatile Object sPaClosingTask;
    static volatile long sPaCloseArmedAt;
    static volatile boolean sPaCloseBypassInput;
    static volatile long sPaCloseBypassAt;
    static volatile int sBypassLogToken;
    static volatile int sLoggedConsumerBypassToken = -1;
    static volatile int sLoggedWinBypassToken = -1;

    static boolean isPaClosePendingValid() {
        return sPaCloseTransition != null && sPaCloseTransitionToken != null
                && (SystemClock.uptimeMillis() - sPaCloseArmedAt) <= 3000L;
    }

    static boolean isPaCloseBypassActive() {
        return sPaCloseBypassInput
                && (SystemClock.uptimeMillis() - sPaCloseBypassAt) <= 2500L;
    }

    static void captureWmsFromTransitionImpl(Object ti) {
        if (sWmsInstance != null || ti == null) return;
        try {
            Object ctrl = XposedHelpers.getObjectField(ti, "mController");
            Object atm = ctrl != null ? XposedHelpers.getObjectField(ctrl, "mAtm") : null;
            Object wms = atm != null ? XposedHelpers.getObjectField(atm, "mWindowManager") : null;
            if (wms != null) sWmsInstance = wms;
        } catch (Throwable ignored) {
        }
    }

    static void refreshInputWindowsLocked(String reason) {
        Object wms = sWmsInstance;
        if (wms == null) {
            log("SS refreshInputWindows skipped (no wms) reason=" + reason);
            return;
        }
        long id = Binder.clearCallingIdentity();
        try {
            Object root = XposedHelpers.getObjectField(wms, "mRoot");
            Object globalLock = XposedHelpers.getObjectField(wms, "mGlobalLock");
            if (root == null || globalLock == null) return;
            synchronized (globalLock) {
                Object dc = XposedHelpers.callMethod(root, "getDefaultDisplay");
                if (dc != null) {
                    Object im = XposedHelpers.callMethod(dc, "getInputMonitor");
                    if (im != null) {
                        XposedHelpers.callMethod(im, "updateInputWindowsLw", Boolean.TRUE);
                    }
                }
                XposedHelpers.callMethod(wms, "scheduleAnimationLocked");
            }
        } catch (Throwable t) {
            log("SS refreshInputWindows err reason=" + reason + " " + t);
        } finally {
            Binder.restoreCallingIdentity(id);
        }
    }

    static void enablePaCloseInputBypass(String reason) {
        if (!isPaClosePendingValid()) return;
        if (sPaCloseBypassInput) return;
        sPaCloseBypassInput = true;
        sPaCloseBypassAt = SystemClock.uptimeMillis();
        sBypassLogToken++;
        refreshInputWindowsLocked(reason);
        log("SS input-bypass ON reason=" + reason + " closingTask=" + str(sPaClosingTask));
    }

    static void clearPaCloseState(String reason, boolean refreshInput) {
        boolean hadState = sPaCloseBypassInput || sPaCloseTransition != null || sPaClosingTask != null;
        sPaCloseBypassInput = false;
        sPaCloseTransition = null;
        sPaCloseTransitionToken = null;
        sPaCloseInterruptedToken = null;
        sPaClosingTask = null;
        sPaCloseArmedAt = 0L;
        sPaCloseBypassAt = 0L;
        if (refreshInput && hadState) {
            refreshInputWindowsLocked(reason);
        }
        if (hadState) {
            log("SS input-bypass OFF reason=" + reason + " refresh=" + refreshInput);
        }
    }

    static boolean isPaBypassBlockedWindow(Object ws) {
        if (ws == null) return false;
        try {
            String title = null;
            try {
                title = str(XposedHelpers.callMethod(ws, "getName"));
            } catch (Throwable ignored) {
            }
            if (title == null || "null".equals(title)) {
                try {
                    Object attrs = XposedHelpers.callMethod(ws, "getAttrs");
                    if (attrs != null) title = str(XposedHelpers.callMethod(attrs, "getTitle"));
                } catch (Throwable ignored) {
                }
            }
            if (title != null && title.contains("recents_window")) {
                return true;
            }
            Object wsTask = XposedHelpers.callMethod(ws, "getTask");
            if (wsTask == null) return false;
            boolean isHome = Boolean.TRUE.equals(
                    XposedHelpers.callMethod(ws, "isActivityTypeHomeOrRecents"));
            if (isHome) return false;
            Object closingTask = sPaClosingTask;
            if (closingTask != null) {
                return wsTask == closingTask;
            }
            Object ar = XposedHelpers.getObjectField(ws, "mActivityRecord");
            return ar != null && !Boolean.TRUE.equals(
                    XposedHelpers.callMethod(ar, "isVisibleRequested"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isTaskVisibleLocked(Object task) {
        if (task == null) return false;
        try {
            if (Boolean.TRUE.equals(XposedHelpers.callMethod(task, "isVisibleRequested"))) return true;
        } catch (Throwable ignored) {
        }
        try {
            if (Boolean.TRUE.equals(XposedHelpers.callMethod(task, "isVisible"))) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    static void recordCloseElementInfo(Object tiObj, List<?> chs, Object closingTask) {
        if (tiObj == null) return;
        try {
            Object task = closingTask != null ? closingTask : sPaClosingTask;
            Object est = null;
            SurfaceControl leash = null;
            String pkg = null;
            if (task != null) {
                try {
                    pkg = str(XposedHelpers.callMethod(task, "getBasePackageName"));
                } catch (Throwable ignored) {
                }
                try {
                    Object stub = XposedHelpers.getObjectField(task, "mTaskStub");
                    if (stub != null) {
                        est = XposedHelpers.callMethod(stub, "getElementSurfaceTransition");
                    }
                } catch (Throwable ignored) {
                }
            }
            if (est != null) {
                try {
                    Object scObj = XposedHelpers.callMethod(est, "getElementSurface");
                    if (scObj instanceof SurfaceControl) leash = (SurfaceControl) scObj;
                } catch (Throwable ignored) {
                }
            }
            if (leash == null && chs != null) {
                for (Object ch : chs) {
                    try {
                        int f = (Integer) XposedHelpers.callMethod(ch, "getFlags");
                        if ((f & 0x80000000) == 0) continue;
                        int mode = (Integer) XposedHelpers.callMethod(ch, "getMode");
                        if (mode != 2 && mode != 4) continue;
                        Object l = XposedHelpers.callMethod(ch, "getLeash");
                        if (l instanceof SurfaceControl) {
                            leash = (SurfaceControl) l;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (task != null || leash != null || est != null) {
                synchronized (sCloseElementInfoByTransition) {
                    sCloseElementInfoByTransition.put(tiObj, new Object[]{task, leash, est, pkg});
                }
            }
        } catch (Throwable t) {
            log("SS recordCloseElementInfo err " + t);
        }
    }

    static void scheduleCloseElementCleanup(final Object[] closeInfo) {
        if (closeInfo == null || closeInfo.length < 4) return;
        ssHandler().postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    Object task = closeInfo[0];
                    SurfaceControl leash = (closeInfo[1] instanceof SurfaceControl)
                            ? (SurfaceControl) closeInfo[1] : null;
                    Object est = closeInfo[2];
                    String pkg = (closeInfo[3] instanceof String) ? (String) closeInfo[3] : null;
                    if (isLeashInActiveClose(leash)) {
                        log("SS close cleanup skipped: still in active close leash=" + leash);
                        return;
                    }
                    if (isLeashInActiveOpen(leash)) {
                        log("SS close cleanup skipped: leash in active open leash=" + leash);
                        return;
                    }
                    boolean stillVisible = (task != null && isTaskVisibleLockedSafe(task))
                            || isAnyVisibleTaskUsingEst(est, leash);
                    if (stillVisible) {
                        ssHideAndDetach(leash, "SS close cancel hide+detach");
                        return;
                    }
                    clearEstFromAllTasks(est, leash);
                    if (task != null && est != null) {
                        try {
                            Object stub = XposedHelpers.getObjectField(task, "mTaskStub");
                            if (stub != null
                                    && XposedHelpers.callMethod(stub, "getElementSurfaceTransition") == est) {
                                XposedHelpers.callMethod(stub, "setElementSurfaceTransition", (Object) null);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    if (pkg != null && est != null) {
                        synchronized (sEstStash) {
                            Object[] v = sEstStash.get(pkg);
                            if (v != null && v[0] == est) {
                                sEstStash.remove(pkg);
                            }
                        }
                    }
                    ssCleanupSurface(leash, "SS close cleanup freed");
                } catch (Throwable t) {
                    log("SS close cleanup err " + t);
                }
            }
        }, 260L);
    }

    static boolean isAllowedIpcUid(int uid, String expectedPkg) {
        if (uid == 1000 || uid == 0) return true;
        try {
            Context c = appCtx();
            if (c == null) return false;
            String[] pkgs = c.getPackageManager().getPackagesForUid(uid);
            if (pkgs != null) {
                for (String p : pkgs) {
                    if (expectedPkg.equals(p)) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static boolean hasPaClosingElementChange(List<?> chs) {
        if (chs == null) return false;
        for (Object ch : chs) {
            try {
                int f = (Integer) XposedHelpers.callMethod(ch, "getFlags");
                if ((f & 0x80000000) == 0) continue;
                int mode = (Integer) XposedHelpers.callMethod(ch, "getMode");
                if (mode != 2 && mode != 4) continue;
                Object leash = XposedHelpers.callMethod(ch, "getLeash");
                if (geomOf(leash) != null) return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    static boolean taskHasPaEst(Object task) {
        if (task == null) return false;
        try {
            Object stub = XposedHelpers.getObjectField(task, "mTaskStub");
            Object est = stub != null ? XposedHelpers.callMethod(stub, "getElementSurfaceTransition") : null;
            return est != null && isSupportedHostPkg(str(XposedHelpers.callMethod(est, "getOpeningPkg")));
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Object resolveClosingTaskFromChanges(List<?> chs, ClassLoader wmLoader) {
        if (chs == null || wmLoader == null) return null;
        try {
            Class<?> taskCls = Class.forName("com.android.server.wm.Task", false, wmLoader);
            for (Object ch : chs) {
                int f = (Integer) XposedHelpers.callMethod(ch, "getFlags");
                if ((f & 0x80000000) != 0) continue;
                int mode = (Integer) XposedHelpers.callMethod(ch, "getMode");
                if (mode != 2 && mode != 4) continue;
                Object ti = XposedHelpers.callMethod(ch, "getTaskInfo");
                if (ti == null) continue;
                int atype = 0;
                try {
                    Object atObj = XposedHelpers.getObjectField(ti, "topActivityType");
                    if (atObj instanceof Integer) atype = (Integer) atObj;
                } catch (Throwable ignored) {
                    try {
                        atype = (Integer) XposedHelpers.callMethod(ti, "getActivityType");
                    } catch (Throwable ignored2) {
                    }
                }
                if (atype == 2 || atype == 3) continue;
                Object wcToken = XposedHelpers.getObjectField(ti, "token");
                if (wcToken != null) {
                    Object task = XposedHelpers.callStaticMethod(taskCls, "fromWindowContainerToken", wcToken);
                    if (task != null) return task;
                }
            }
        } catch (Throwable t) {
            log("SS resolveClosingTaskFromChanges err " + t);
        }
        return null;
    }

    static int[] analyzeHomeInChanges(List<?> chs) {
        int homePresent = 0;
        int homeOpening = 0;
        if (chs == null) return new int[]{0, 0};
        for (Object ch : chs) {
            if (ch == null) continue;
            try {
                int f = (Integer) XposedHelpers.callMethod(ch, "getFlags");
                if ((f & 0x80000000) != 0) continue;
                Object ti = XposedHelpers.callMethod(ch, "getTaskInfo");
                if (ti == null) continue;
                int atype = 0;
                try {
                    Object atObj = XposedHelpers.getObjectField(ti, "topActivityType");
                    if (atObj instanceof Integer) atype = (Integer) atObj;
                } catch (Throwable ignored) {
                    try {
                        atype = (Integer) XposedHelpers.callMethod(ti, "getActivityType");
                    } catch (Throwable ignored2) {
                    }
                }
                if (atype == 2 || atype == 3) {
                    homePresent = 1;
                    int mode = (Integer) XposedHelpers.callMethod(ch, "getMode");
                    if (mode == 1 || mode == 3) {
                        homeOpening = 1;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return new int[]{homePresent, homeOpening};
    }

    static Object resolveTaskFromChange(Object ch, Class<?> taskCls) {
        if (ch == null || taskCls == null) return null;
        try {
            Object ti = XposedHelpers.callMethod(ch, "getTaskInfo");
            if (ti == null) return null;
            Object wcToken = XposedHelpers.getObjectField(ti, "token");
            if (wcToken == null) return null;
            return XposedHelpers.callStaticMethod(taskCls, "fromWindowContainerToken", wcToken);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void transferPaEstBetweenSamePkgTasks(List<?> chs, ClassLoader wmLoader) {
        if (chs == null || wmLoader == null) return;
        try {
            Class<?> taskCls = Class.forName("com.android.server.wm.Task", false, wmLoader);
            List<Object> closingTasks = new ArrayList<>();
            List<Object> openingTasks = new ArrayList<>();
            for (Object ch : chs) {
                if (ch == null) continue;
                int f = (Integer) XposedHelpers.callMethod(ch, "getFlags");
                if ((f & 0x80000000) != 0) continue;
                int mode = (Integer) XposedHelpers.callMethod(ch, "getMode");
                Object task = resolveTaskFromChange(ch, taskCls);
                if (task == null) continue;
                if (mode == 2 || mode == 4) {
                    closingTasks.add(task);
                } else if (mode == 1 || mode == 3) {
                    openingTasks.add(task);
                }
            }
            for (Object closingTask : closingTasks) {
                Object stub = XposedHelpers.getObjectField(closingTask, "mTaskStub");
                Object est = stub != null
                        ? XposedHelpers.callMethod(stub, "getElementSurfaceTransition") : null;
                if (est == null || !isPaEst(est) || validEstLeash(est) == null) continue;
                String closingPkg = str(XposedHelpers.callMethod(closingTask, "getBasePackageName"));
                for (Object openingTask : openingTasks) {
                    if (openingTask == closingTask) continue;
                    String openingPkg = str(XposedHelpers.callMethod(openingTask, "getBasePackageName"));
                    if (closingPkg != null && !"null".equals(closingPkg) && closingPkg.equals(openingPkg)) {
                        setTaskEst(openingTask, est);
                        setTaskEst(closingTask, null);
                        log("SS transfer PA EST pkg=" + closingPkg
                                + " from=" + str(closingTask) + " to=" + str(openingTask));
                        return;
                    }
                }
            }
        } catch (Throwable t) {
            log("SS transferPaEst err " + t);
        }
    }

    static boolean sanitizeElementChanges(List<?> chs, boolean homePresent, boolean homeOpening, boolean allowParallelMergeOpen) {
        if (chs == null || chs.isEmpty()) return false;
        boolean keptPaElement = false;
        boolean keptParallelOpen = false;
        java.util.Iterator<?> it = chs.iterator();
        while (it.hasNext()) {
            Object ch = it.next();
            if (ch == null) continue;
            try {
                int f = (Integer) XposedHelpers.callMethod(ch, "getFlags");
                if ((f & 0x80000000) == 0) continue;
                int mode = (Integer) XposedHelpers.callMethod(ch, "getMode");
                Object leash = XposedHelpers.callMethod(ch, "getLeash");
                if (!(leash instanceof SurfaceControl) || !((SurfaceControl) leash).isValid()) {
                    try {
                        it.remove();
                        log("SS sanitize: removed invalid element change leash=" + leash);
                    } catch (Throwable ignored) {
                    }
                    continue;
                }
                if (!isPaElementLeash(leash)) continue;
                boolean isCloseMode = (mode == 2 || mode == 4);
                boolean isOpenMode = (mode == 1 || mode == 3);
                if (!homePresent) {
                    if (allowParallelMergeOpen && isOpenMode && !keptPaElement) {
                        keptPaElement = true;
                        keptParallelOpen = true;
                        log("SS sanitize: KEPT parallel merge OPEN element mode=" + mode);
                        continue;
                    }
                    try {
                        it.remove();
                        log("SS sanitize: removed non-home PA element mode=" + mode);
                    } catch (Throwable ignored) {
                    }
                    continue;
                }
                boolean matchesDirection = homeOpening ? isCloseMode : isOpenMode;
                if (!matchesDirection || keptPaElement) {
                    try {
                        it.remove();
                        log("SS sanitize: removed mismatched/dup PA element mode=" + mode
                                + " homeOpening=" + homeOpening);
                    } catch (Throwable ignored) {
                    }
                    continue;
                }
                keptPaElement = true;
            } catch (Throwable t) {
                log("SS sanitize err " + t);
            }
        }
        return keptParallelOpen;
    }

    static boolean isRecentsAnimateToHomeNow(ClassLoader wmLoader) {
        try {
            if (wmLoader == null) return false;
            Class<?> stubCls = Class.forName("com.android.server.wm.TransitionControllerStub", false, wmLoader);
            Object inst = XposedHelpers.callStaticMethod(stubCls, "get");
            return inst != null && Boolean.TRUE.equals(XposedHelpers.callMethod(inst, "isRecentsAnimateToHome"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void armPaCloseTransition(Object tr, Object closingTask, String source,
                                     ClassLoader wmLoader, boolean allowAutoBypass) {
        if (tr == null) return;
        try {
            Object tokObj = XposedHelpers.callMethod(tr, "getToken");
            if (!(tokObj instanceof IBinder)) return;
            sPaCloseTransition = tr;
            sPaCloseTransitionToken = (IBinder) tokObj;
            sPaCloseInterruptedToken = null;
            if (closingTask != null) sPaClosingTask = closingTask;
            sPaCloseArmedAt = SystemClock.uptimeMillis();
            boolean remoteToRecent = false;
            try {
                Object tStub = XposedHelpers.getObjectField(tr, "mTransitionStub");
                if (tStub != null) {
                    remoteToRecent = Boolean.TRUE.equals(XposedHelpers.callMethod(tStub, "isRemoteToRecent"));
                }
            } catch (Throwable ignored) {
            }
            boolean recentsToHome = isRecentsAnimateToHomeNow(wmLoader);
            log("SS close armed (" + source + ") remoteToRecent=" + remoteToRecent
                    + " recentsToHome=" + recentsToHome + " allowAuto=" + allowAutoBypass
                    + " task=" + str(closingTask));
            if (allowAutoBypass && (remoteToRecent || recentsToHome)) {
                enablePaCloseInputBypass(source + (remoteToRecent ? ":remoteToRecent" : ":recentsToHome"));
            }
        } catch (Throwable t) {
            log("SS armPaCloseTransition err " + t);
        }
    }
    private void hookSystemServer(final XC_LoadPackage.LoadPackageParam lp) {
        log("system_server loaded");
        sWmLoader = lp.classLoader;

        // Register custom Binder IPC early so SystemUI can bind immediately on hot-reload.
        try {
            Class<?> wmsCls = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.WindowManagerService", lp.classLoader);
            if (wmsCls != null) {
                XposedBridge.hookAllMethods(wmsCls, "onTransact", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (sWmsInstance == null) sWmsInstance = param.thisObject;
                        if (param.args == null || param.args.length < 2
                                || !(param.args[0] instanceof Integer)) {
                            return;
                        }
                        int code = (Integer) param.args[0];
                        if (code != CODE_REGISTER_SHELL_CANCEL && code != CODE_PA_CANCEL_CLOSE) return;
                        try {
                            if (code == CODE_REGISTER_SHELL_CANCEL) {
                                if (!isAllowedIpcUid(Binder.getCallingUid(), "com.android.systemui")) {
                                    log("SS reject Shell cancel reg uid=" + Binder.getCallingUid());
                                    param.setResult(Boolean.FALSE);
                                    return;
                                }
                                Parcel data = (Parcel) param.args[1];
                                data.enforceInterface(IPC_IFACE_WMS);
                                IBinder incoming = data.readStrongBinder();
                                boolean changed = (sShellCancelCallback != incoming);
                                sShellCancelCallback = incoming;
                                if (changed) {
                                    log("SS registered Shell cancel callback binder=" + sShellCancelCallback);
                                }
                                if (param.args.length >= 3 && param.args[2] instanceof Parcel) {
                                    Parcel reply = (Parcel) param.args[2];
                                    reply.writeNoException();
                                    reply.writeInt(1);
                                }
                                param.setResult(Boolean.TRUE);
                                return;
                            }
                            if (code == CODE_PA_CANCEL_CLOSE) {
                                int callingUid = Binder.getCallingUid();
                                if (!isAllowedIpcUid(callingUid, PA) && !isAllowedIpcUid(callingUid, QSB)) {
                                    log("SS reject PA cancel uid=" + Binder.getCallingUid());
                                    param.setResult(Boolean.FALSE);
                                    return;
                                }
                                Parcel data = (Parcel) param.args[1];
                                data.enforceInterface(IPC_IFACE_WMS);
                                String reason = data.readString();
                                IBinder token = sPaCloseTransitionToken;
                                if (token != null) {
                                    sPaCloseInterruptedToken = token;
                                }
                                IBinder shellCb = sShellCancelCallback;
                                boolean forwarded = false;
                                if (shellCb != null && shellCb.isBinderAlive()) {
                                    long id = Binder.clearCallingIdentity();
                                    Parcel out = Parcel.obtain();
                                    try {
                                        out.writeInterfaceToken(IPC_IFACE_SHELL);
                                        out.writeStrongBinder(token);
                                        out.writeString(reason);
                                        forwarded = shellCb.transact(1, out, null, IBinder.FLAG_ONEWAY);
                                    } catch (Throwable err) {
                                        log("SS forward cancel err " + err);
                                    } finally {
                                        out.recycle();
                                        Binder.restoreCallingIdentity(id);
                                    }
                                }
                                if (!forwarded) {
                                    clearPaCloseState("pa_cancel_noshell:" + reason, true);
                                    if (token != null) sPaCloseInterruptedToken = token;
                                } else if (sPaCloseBypassInput) {
                                    sPaCloseBypassAt = SystemClock.uptimeMillis() - 1800L;
                                }
                                log("SS forwarded PA cancel to Shell token=" + token
                                        + " forwarded=" + forwarded + " reason=" + reason);
                                param.setResult(Boolean.TRUE);
                            }
                        } catch (Throwable t) {
                            log("SS WMS onTransact ipc err code=0x" + Integer.toHexString(code)
                                    + " " + Log.getStackTraceString(t));
                            param.setResult(Boolean.FALSE);
                        }
                    }
                });
                log("SS hooked WindowManagerService.onTransact");
            }
        } catch (Throwable t) {
            log("SS WMS.onTransact hook failed " + t);
        }

        // Some router/redirect launches reach ActivityRecord.setOptions directly
        // instead of ActivityStarterImpl.setElementSurfaceTransition. Capture the
        // transition here as well so screen-time-style widgets keep their element
        // metadata when the first router Activity is created.
        try {
            Class<?> arCls = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.ActivityRecord", lp.classLoader);
            if (arCls != null) {
                XposedBridge.hookAllMethods(arCls, "setOptions", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length == 0 || param.args[0] == null) return;
                            Object opts = param.args[0];
                            Object est = XposedHelpers.callMethod(opts, "getElementSurfaceTransition");
                            if (est == null) return;
                            String openingPkg = str(XposedHelpers.callMethod(est, "getOpeningPkg"));
                            stashEst(est, openingPkg);
                            if (!isSupportedHostPkg(openingPkg)) return;
                            Object task = XposedHelpers.callMethod(param.thisObject, "getTask");
                            boolean attached = false;
                            if (task != null) {
                                Object stub = XposedHelpers.getObjectField(task, "mTaskStub");
                                Object cur = stub != null
                                        ? XposedHelpers.callMethod(stub, "getElementSurfaceTransition") : null;
                                if (cur == null || isPaEst(cur)) {
                                    setTaskEst(task, est);
                                    attached = true;
                                }
                            }
                            log("SS ActivityRecord.setOptions EST target="
                                    + str(XposedHelpers.callMethod(est, "getPackageName"))
                                    + " attached=" + attached);
                        } catch (Throwable t) {
                            log("SS ActivityRecord.setOptions err " + Log.getStackTraceString(t));
                        }
                    }
                });
                log("SS hooked ActivityRecord.setOptions");
            }
        } catch (Throwable t) {
            log("SS ActivityRecord.setOptions hook failed " + t);
        }

        // 2.1 ActivityStarterImpl.setElementSurfaceTransition(Task, ActivityRecord, ActivityOptions)
        try {
            Class<?> asi = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.ActivityStarterImpl", lp.classLoader);
            if (asi == null) {
                log("SS: ActivityStarterImpl not found");
            } else {
                XposedBridge.hookAllMethods(asi, "setElementSurfaceTransition", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object task = param.args[0];
                            Object ar = param.args[1];
                            Object opts = param.args[2];
                            if (opts == null) {
                                log("SS setEST: opts null");
                                return;
                            }
                            Object est = XposedHelpers.callMethod(opts, "getElementSurfaceTransition");
                            if (est == null) {
                                log("SS setEST: no element transition in options");
                                return;
                            }
                            String openingPkg = str(XposedHelpers.callMethod(est, "getOpeningPkg"));
                            stashEst(est, openingPkg);
                            Object stub = task != null ? XposedHelpers.getObjectField(task, "mTaskStub") : null;
                            Object cur = stub != null
                                    ? XposedHelpers.callMethod(stub, "getElementSurfaceTransition") : null;
                            boolean occl = false;
                            try {
                                occl = (Boolean) XposedHelpers.callMethod(ar, "occludesParent");
                            } catch (Throwable ignored) {
                            }
                            log("SS setEST: openingPkg=" + openingPkg + " task=" + str(task)
                                    + " ar=" + str(ar) + " occludesParent=" + occl
                                    + " attached=" + (cur != null));
                            if (!isSupportedHostPkg(openingPkg)) {
                                log("SS setEST: skip force (openingPkg not PA)");
                                return;
                            }
                            if (stub == null) {
                                log("SS setEST: task/stub null -> 交给 late attach");
                                return;
                            }
                            if (cur == null || (isPaEst(cur) && cur != est)) {
                                setTaskEst(task, est);
                                Object after = XposedHelpers.callMethod(stub, "getElementSurfaceTransition");
                                log("SS setEST: FORCED attach -> " + (after != null));
                            } else if (cur == est) {
                                synchronized (sEstTasks) {
                                    sEstTasks.put(task, est);
                                }
                            }
                        } catch (Throwable t) {
                            log("SS setEST err " + Log.getStackTraceString(t));
                        }
                    }
                });
                // 2.1b 兜底：Task 还没建（task==null）时上面挂不上，这里在系统读取元素信息前补挂
                XposedBridge.hookAllMethods(XposedHelpers.findClassIfExists("com.android.server.wm.WindowManagerServiceImpl", lp.classLoader), "getElementChangeByOpenTask", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object task = param.args[0];
                            if (task == null) return;
                            Object stub = XposedHelpers.getObjectField(task, "mTaskStub");
                            if (stub == null) return;
                            Object cur = XposedHelpers.callMethod(stub, "getElementSurfaceTransition");
                            String pkg = str(XposedHelpers.callMethod(task, "getBasePackageName"));
                            if (cur != null && isPaEst(cur) && validEstLeash(cur) == null) {
                                setTaskEst(task, null);
                                cur = null;
                            }
                            Object freshEst = takeStashedEst(pkg, OPEN_ATTACH_TTL_MS);
                            if (freshEst != null) {
                                SurfaceControl sc = validEstLeash(freshEst);
                                if (sc != null) {
                                    if (cur == null || (isPaEst(cur) && cur != freshEst)) {
                                        setTaskEst(task, freshEst);
                                        log("SS late: FORCE attached pkg=" + pkg + " surface=" + sc);
                                    } else if (cur == freshEst) {
                                        synchronized (sEstTasks) {
                                            sEstTasks.put(task, cur);
                                        }
                                    }
                                    return;
                                }
                            }
                            if (cur != null && isPaEst(cur)) {
                                setTaskEst(task, null);
                                log("SS late: cleared stale PA EST pkg=" + pkg);
                            } else if (cur == null) {
                                log("SS late: no stash pkg=" + pkg);
                            }
                        } catch (Throwable t) {
                            log("SS late err " + Log.getStackTraceString(t));
                        }
                    }
                });                log("SS hooked ActivityStarterImpl.setElementSurfaceTransition");
            }
        } catch (Throwable t) {
            log("SS setEST hook failed " + t);
        }

        // 2.2 WindowManagerServiceImpl.getElementChangeByOpenTask -> element Change 是否真的被创建
        try {
            Class<?> wmsi = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.WindowManagerServiceImpl", lp.classLoader);
            if (wmsi != null) {
                XposedBridge.hookAllMethods(wmsi, "getElementChangeByOpenTask", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object task = param.args[0];
                            Object orig = param.args[1];
                            Object out = param.getResult();
                            if (out != null) {
                                int flags = (Integer) XposedHelpers.callMethod(out, "getFlags");
                                int mode = (Integer) XposedHelpers.callMethod(out, "getMode");
                                Object sb = XposedHelpers.callMethod(out, "getStartAbsBounds");
                                Object eb = XposedHelpers.callMethod(out, "getEndAbsBounds");
                                Object mc = XposedHelpers.callMethod(out, "getMiuiChange");
                                Object rad = XposedHelpers.callMethod(mc, "getCornerRadius");
                                Object type = null;
                                try {
                                    type = XposedHelpers.callMethod(mc, "getElementTransitionType");
                                } catch (Throwable ignored) {
                                }
                                Object leash = XposedHelpers.callMethod(out, "getLeash");
                                if ((flags & 0x80000000) != 0) {
                                    rememberLeashGeom(leash, sb, rad);
                                    if (leash instanceof SurfaceControl) {
                                        markTrustedOverlay((SurfaceControl) leash, null,
                                                "SS getElementChangeByOpenTask");
                                    }
                                }
                                log("SS CHANGE CREATED flags=0x" + Integer.toHexString(flags)
                                        + " isElement=" + ((flags & 0x80000000) != 0)
                                        + " mode=" + mode + " start=" + str(sb) + " end=" + str(eb)
                                        + " corner=" + str(rad) + " elType=" + str(type)
                                        + " task=" + str(task));
                            } else {
                                Object stub = task != null
                                        ? XposedHelpers.getObjectField(task, "mTaskStub") : null;
                                Object cur = stub != null
                                        ? XposedHelpers.callMethod(stub, "getElementSurfaceTransition") : null;
                                if (cur != null) {
                                    int omode = (Integer) XposedHelpers.callMethod(orig, "getMode");
                                    log("SS CHANGE MISSING (task has EST, origMode=" + omode + ")");
                                }
                            }
                        } catch (Throwable t) {
                            log("SS change err " + t);
                        }
                    }
                });
                log("SS hooked getElementChangeByOpenTask");

                // Reattach the saved PA transition immediately before a close
                // element Change is requested. Health keeps a router task and
                // several internal Activities; those launches can clear the
                // TaskStub field even though the original element surface is
                // still the correct return target.
                XposedBridge.hookAllMethods(wmsi, "getElementChangeByCloseTask", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args != null && param.args.length > 0) {
                                attachStashedEst(param.args[0], "getElementChangeByCloseTask");
                            }
                        } catch (Throwable t) {
                            log("SS close EST hook err " + Log.getStackTraceString(t));
                        }
                    }
                });
                log("SS hooked getElementChangeByCloseTask");
            } else {
                log("SS: WindowManagerServiceImpl not found");
            }
        } catch (Throwable t) {
            log("SS change hook failed " + t);
        }

        // 2.3 TransitionImpl.updateElementChange -> element Change 是否被移除
        try {
            Class<?> ti = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.TransitionImpl", lp.classLoader);
            if (ti != null) {
                XposedBridge.hookAllMethods(ti, "calculateChange", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length < 2) return;
                            Object change = param.args[1];
                            int mode = (Integer) XposedHelpers.callMethod(change, "getMode");
                            if (mode == 2 || mode == 4) {
                                attachStashedEst(taskOf(param.args[0]),
                                        "TransitionImpl.calculateChange mode=" + mode);
                            }
                        } catch (Throwable t) {
                            log("SS calculateChange EST hook err " + Log.getStackTraceString(t));
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length < 5
                                    || param.args[0] == null || param.args[1] == null || param.args[4] == null) {
                                return;
                            }
                            int mode = (Integer) XposedHelpers.callMethod(param.args[1], "getMode");
                            if (mode != 1 && mode != 3) return;
                            Object task = taskOf(param.args[0]);
                            if (task == null) return;
                            Object stub = XposedHelpers.getObjectField(task, "mTaskStub");
                            if (stub == null) return;
                            Object est = XposedHelpers.callMethod(stub, "getElementSurfaceTransition");
                            if (est == null) return;
                            if (!isSupportedHostPkg(str(XposedHelpers.callMethod(est, "getOpeningPkg")))) return;
                            Object cb = XposedHelpers.callMethod(est, "getUpdateCallback");
                            if (cb == null) return;
                            Object mti = XposedHelpers.callMethod(param.args[4], "getMiuiTransitionInfo");
                            if (mti == null) return;
                            if (XposedHelpers.callMethod(mti, "getSurfaceInfoUpdateCallback") == null) {
                                XposedHelpers.callMethod(mti, "setSurfaceInfoUpdateCallback", cb);
                                log("SS calculateChange: set OPEN callback mode=" + mode);
                            }
                            try {
                                if (XposedHelpers.callMethod(param.thisObject, "getSurfaceInfoUpdateCallback") == null) {
                                    XposedHelpers.callMethod(param.thisObject, "setSurfaceInfoUpdateCallback", cb);
                                    log("SS calculateChange: set TransitionImpl OPEN callback mode=" + mode);
                                }
                            } catch (Throwable ignored) {
                            }
                        } catch (Throwable t) {
                            log("SS calculateChange OPEN cb err " + Log.getStackTraceString(t));
                        }
                    }
                });
                log("SS hooked TransitionImpl.calculateChange for close EST restore");
                XposedBridge.hookAllMethods(ti, "updateElementChange", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            captureWmsFromTransitionImpl(param.thisObject);
                            Object info = param.args[0];
                            Object mti = XposedHelpers.callMethod(info, "getMiuiTransitionInfo");
                            int mf = (Integer) XposedHelpers.callMethod(mti, "getMiuiFlags");
                            List<?> chs = (List<?>) XposedHelpers.callMethod(info, "getChanges");
                            int[] homeFlags = analyzeHomeInChanges(chs);
                            boolean homePresent = homeFlags[0] != 0;
                            boolean homeOpening = homeFlags[1] != 0;
                            if (!homePresent) {
                                transferPaEstBetweenSamePkgTasks(chs, lp.classLoader);
                            }
                            boolean allowParallelMergeOpen = false;
                            boolean keptParallelOpen = sanitizeElementChanges(
                                    chs, homePresent, homeOpening, allowParallelMergeOpen);
                            if (keptParallelOpen && (mf & 1) == 0) {
                                try {
                                    XposedHelpers.callMethod(mti, "setMiuiFlags", Integer.valueOf(mf | 1));
                                    mf = (Integer) XposedHelpers.callMethod(mti, "getMiuiFlags");
                                    log("SS parallel merge: set miuiFlags|=1 -> " + mf);
                                } catch (Throwable flagErr) {
                                    log("SS parallel merge setMiuiFlags err " + flagErr);
                                }
                            }
                            if (homeOpening) {
                                fixClosingElementGeometry(chs, mti, mf);
                                mf = (Integer) XposedHelpers.callMethod(mti, "getMiuiFlags");
                            }
                            Object closingTask = homeOpening ? resolveClosingTaskFromChanges(chs, lp.classLoader) : null;
                            if (homeOpening && (hasPaClosingElementChange(chs) || taskHasPaEst(closingTask))) {
                                Object tr = XposedHelpers.getObjectField(param.thisObject, "mTransition");
                                armPaCloseTransition(tr, closingTask, "updateElementChange", lp.classLoader, true);
                                recordCloseElementInfo(param.thisObject, chs, closingTask);
                            }
                            int element = 0;
                            StringBuilder sb = new StringBuilder();
                            if (chs != null) {
                                for (Object ch : chs) {
                                    int f = (Integer) XposedHelpers.callMethod(ch, "getFlags");
                                    if ((f & 0x80000000) != 0) {
                                        element++;
                                        sb.append("[mode=").append(XposedHelpers.callMethod(ch, "getMode"))
                                                .append(" start=").append(XposedHelpers.callMethod(ch, "getStartAbsBounds"))
                                                .append(" end=").append(XposedHelpers.callMethod(ch, "getEndAbsBounds"))
                                                .append("]");
                                    }
                                }
                            }
                            log("SS updateElementChange miuiFlags=" + mf + " changes="
                                    + (chs == null ? -1 : chs.size()) + " element=" + element + sb);
                        } catch (Throwable t) {
                            log("SS updateElementChange err " + t);
                        }
                    }
                });
                log("SS hooked TransitionImpl.updateElementChange");
            }
        } catch (Throwable t) {
            log("SS updateElementChange hook failed " + t);
        }

        // 2.4 TransitionImpl.notifyElementAnimationStart -> 系统认为 element 动画开始（会回调 client）
        try {
            Class<?> ti = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.TransitionImpl", lp.classLoader);
            if (ti != null) {
                XposedBridge.hookAllMethods(ti, "notifyElementAnimationStart", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object info = param.args[0];
                            log("SS notifyElementAnimationStart infoId="
                                    + XposedHelpers.callMethod(info, "getDebugId"));
                        } catch (Throwable ignored) {
                        }
                    }
                });
                log("SS hooked notifyElementAnimationStart");
            }
        } catch (Throwable t) {
            log("SS notifyElementAnimationStart hook failed " + t);
        }

        // 2.5 Interrupt Open-to-Close rescue: keep elementSurface out of TransitionRoot cleanup
        try {
            Class<?> ti = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.TransitionImpl", lp.classLoader);
            if (ti != null) {
                XposedBridge.hookAllMethods(ti, "reparentElementSurface", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length < 2
                                    || param.args[0] == null
                                    || !(param.args[1] instanceof SurfaceControl.Transaction)) {
                                return;
                            }
                            List<?> chs = (List<?>) XposedHelpers.callMethod(param.args[0], "getChanges");
                            if (chs == null) return;
                            for (Object ch : chs) {
                                int f = (Integer) XposedHelpers.callMethod(ch, "getFlags");
                                if ((f & 0x80000000) == 0) continue;
                                int mode = (Integer) XposedHelpers.callMethod(ch, "getMode");
                                Object leashObj = XposedHelpers.callMethod(ch, "getLeash");
                                if (!isPaElementLeash(leashObj)) {
                                    continue;
                                }
                                SurfaceControl leash = (SurfaceControl) leashObj;
                                if (mode == 1 || mode == 3) {
                                    markTrustedOverlay(leash, param.args[1], "SS reparent OPEN trusted");
                                    synchronized (sOpenElementLeashByTransition) {
                                        sOpenElementLeashByTransition.put(param.thisObject, leash);
                                    }
                                } else if (mode == 2 || mode == 4) {
                                    markTrustedOverlay(leash, param.args[1], "SS reparent CLOSE trusted");
                                }
                            }
                        } catch (Throwable t) {
                            log("SS reparentElementSurface hook err " + Log.getStackTraceString(t));
                        }
                    }
                });
                log("SS hooked reparentElementSurface");

                XposedBridge.hookAllMethods(ti, "finishTransition", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            captureWmsFromTransitionImpl(param.thisObject);
                            Object tr = XposedHelpers.getObjectField(param.thisObject, "mTransition");
                            boolean wasInterrupted = false;
                            IBinder interruptedTok = sPaCloseInterruptedToken;
                            if (tr != null && interruptedTok != null) {
                                try {
                                    Object tokObj = XposedHelpers.callMethod(tr, "getToken");
                                    wasInterrupted = (tokObj == interruptedTok || interruptedTok.equals(tokObj));
                                } catch (Throwable ignored) {
                                }
                            }
                            if (tr != null && tr == sPaCloseTransition) {
                                clearPaCloseState("TransitionImpl.finishTransition", false);
                            }
                            if (wasInterrupted) {
                                sPaCloseInterruptedToken = null;
                            }
                            Object[] rescueEntry;
                            synchronized (sRescueByTransition) {
                                rescueEntry = sRescueByTransition.remove(param.thisObject);
                            }
                            SurfaceControl rescued = (rescueEntry != null && rescueEntry.length > 1
                                    && rescueEntry[1] instanceof SurfaceControl)
                                    ? (SurfaceControl) rescueEntry[1] : null;
                            boolean committed = rescueEntry != null && rescueEntry.length > 3
                                    && Boolean.TRUE.equals(rescueEntry[3]);
                            SurfaceControl openLeash;
                            synchronized (sOpenElementLeashByTransition) {
                                openLeash = sOpenElementLeashByTransition.remove(param.thisObject);
                            }
                            Object[] closeInfo;
                            synchronized (sCloseElementInfoByTransition) {
                                closeInfo = sCloseElementInfoByTransition.remove(param.thisObject);
                            }
                            if (rescued != null && rescued.isValid()) {
                                if (wasInterrupted || !committed) {
                                    Object finishT = null;
                                    Object trRef = tr != null ? tr : (rescueEntry != null ? rescueEntry[0] : null);
                                    if (trRef != null) {
                                        try {
                                            finishT = XposedHelpers.getObjectField(trRef, "mFinishTransaction");
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                    ssHideAndDetachInTx(rescued, finishT);
                                    ssHideAndDetach(rescued, wasInterrupted
                                            ? "SS finishTransition interrupted hide+detach"
                                            : "SS finishTransition uncommitted hide+detach");
                                } else {
                                    SurfaceControl wl = windowingLayerOfTransitionImpl(param.thisObject);
                                    rescueLeashToWindowingLayer(rescued, null, wl, true,
                                            "SS finishTransition interrupt rescue");
                                }
                            } else if (openLeash != null && openLeash.isValid() && !isLeashInActiveClose(openLeash)) {
                                ssHideAndDetach(openLeash, "SS finishTransition OPEN hide+detach");
                            }
                            if (closeInfo != null) {
                                scheduleCloseElementCleanup(closeInfo);
                            }
                        } catch (Throwable t) {
                            log("SS finishTransition rescue err " + Log.getStackTraceString(t));
                        }
                    }
                });
                log("SS hooked TransitionImpl.finishTransition");
            }
        } catch (Throwable t) {
            log("SS rescue TransitionImpl hooks failed " + t);
        }

        try {
            Class<?> wmsi = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.WindowManagerServiceImpl", lp.classLoader);
            if (wmsi != null) {
                XposedBridge.hookAllMethods(wmsi, "animateToHome", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length < 2
                                    || !(param.args[1] instanceof Integer)) {
                                return;
                            }
                            boolean toHomeArg = Boolean.TRUE.equals(param.args[0]);
                            int taskId = (Integer) param.args[1];
                            if (taskId <= 0) return;
                            Object wms = XposedHelpers.getObjectField(param.thisObject, "mWmService");
                            if (wms != null && sWmsInstance == null) sWmsInstance = wms;
                            Object root = wms != null ? XposedHelpers.getObjectField(wms, "mRoot") : null;
                            if (root == null) return;
                            Object globalLock = XposedHelpers.getObjectField(wms, "mGlobalLock");
                            Object task;
                            if (globalLock != null) {
                                synchronized (globalLock) {
                                    task = XposedHelpers.callMethod(root, "getRootTask", taskId);
                                }
                            } else {
                                task = XposedHelpers.callMethod(root, "getRootTask", taskId);
                            }
                            if (task == null) return;
                            Object stub = XposedHelpers.getObjectField(task, "mTaskStub");
                            Object est = stub != null
                                    ? XposedHelpers.callMethod(stub, "getElementSurfaceTransition") : null;
                            if (est == null) return;
                            if (!isSupportedHostPkg(str(XposedHelpers.callMethod(est, "getOpeningPkg")))) return;
                            Object leashObj = XposedHelpers.callMethod(est, "getElementSurface");
                            if (!(leashObj instanceof SurfaceControl)) return;
                            SurfaceControl leash = (SurfaceControl) leashObj;
                            String pkg = str(XposedHelpers.callMethod(task, "getBasePackageName"));
                            Object dc = XposedHelpers.callMethod(root, "getDefaultDisplay");
                            Object tc = dc != null ? XposedHelpers.getObjectField(dc, "mTransitionController") : null;
                            Object playingRecent = tc != null
                                    ? XposedHelpers.callMethod(tc, "getPlayingRecentTransition") : null;
                            if (playingRecent != null) {
                                Object tStub = XposedHelpers.getObjectField(playingRecent, "mTransitionStub");
                                Object wlObj = XposedHelpers.callMethod(dc, "getWindowingLayer");
                                SurfaceControl wl = (wlObj instanceof SurfaceControl) ? (SurfaceControl) wlObj : null;
                                if (tStub != null) {
                                    synchronized (sRescueByTransition) {
                                        sRescueByTransition.put(tStub,
                                                new Object[]{playingRecent, leash, wl, Boolean.valueOf(toHomeArg)});
                                    }
                                    synchronized (sCloseElementInfoByTransition) {
                                        sCloseElementInfoByTransition.put(tStub,
                                                new Object[]{task, leash, est, pkg});
                                    }
                                }
                                Object finishT = XposedHelpers.getObjectField(playingRecent, "mFinishTransaction");
                                markTrustedOverlay(leash, null, "SS animateToHome trusted");
                                if (toHomeArg && finishT instanceof SurfaceControl.Transaction) {
                                    rescueLeashToWindowingLayer(leash, finishT, wl, true,
                                            "SS animateToHome finishT rescue");
                                }
                                log("SS animateToHome: toHome=" + toHomeArg + " armed rescue leash=" + leash
                                        + " hasFinishT=" + (finishT instanceof SurfaceControl.Transaction));
                                armPaCloseTransition(playingRecent, task, "animateToHome:" + toHomeArg,
                                        lp.classLoader, toHomeArg);
                            }
                        } catch (Throwable t) {
                            log("SS animateToHome rescue err " + Log.getStackTraceString(t));
                        }
                    }
                });
                log("SS hooked animateToHome");

                XposedBridge.hookAllMethods(wmsi, "updateKeyInterceptAndAnimation", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object wms = XposedHelpers.getObjectField(param.thisObject, "mWmService");
                            if (wms != null && sWmsInstance == null) sWmsInstance = wms;
                            if (param.args == null || param.args.length < 3 || !(param.args[2] instanceof Integer)) return;
                            int animState = (Integer) param.args[2];
                            if ((animState == -1 || animState == 1) && sPaCloseBypassInput) {
                                clearPaCloseState("updateKeyIntercept:state=" + animState, true);
                            }
                        } catch (Throwable t) {
                            log("SS updateKeyIntercept err " + t);
                        }
                    }
                });
                log("SS hooked updateKeyInterceptAndAnimation");
            }
        } catch (Throwable t) {
            log("SS animateToHome hook failed " + t);
        }

        // 2.6 PA close touch-interruption hooks (gesture state, abort, input bypass, occlusion, r2r)
        try {
            Class<?> ti2 = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.TransitionImpl$2", lp.classLoader);
            if (ti2 != null) {
                XposedBridge.hookAllMethods(ti2, "onGestureStateUpdated", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            if (param.args == null || param.args.length == 0
                                    || !(param.args[0] instanceof Integer)) {
                                return;
                            }
                            int st = (Integer) param.args[0];
                            if (st == 0 || st == 2 || st == 9) {
                                updatePendingRescueForGesture(st);
                            }
                            if (isPaClosePendingValid()) {
                                log("SS onGestureStateUpdated state=" + st + " bypass=" + sPaCloseBypassInput);
                                if (st == 1 || st == 5) {
                                    updatePendingRescueForGesture(st);
                                    if (!sPaCloseBypassInput) {
                                        enablePaCloseInputBypass("gestureState=" + st);
                                    }
                                } else if (st == 0 || st == 2 || st == 9) {
                                    clearPaCloseState("gestureState=" + st, true);
                                }
                            }
                        } catch (Throwable t) {
                            log("SS onGestureStateUpdated err " + t);
                        }
                    }
                });
                log("SS hooked TransitionImpl$2.onGestureStateUpdated");
            }
        } catch (Throwable t) {
            log("SS TransitionImpl$2 hook failed " + t);
        }

        try {
            Class<?> tcCls = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.TransitionController", lp.classLoader);
            if (tcCls != null) {
                XposedBridge.hookAllMethods(tcCls, "onAbort", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object tr = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                            if (tr == null) return;
                            if (tr == sPaCloseTransition) {
                                clearPaCloseState("TransitionController.onAbort", true);
                            }
                            Object tStub = null;
                            try {
                                tStub = XposedHelpers.getObjectField(tr, "mTransitionStub");
                            } catch (Throwable ignored) {
                            }
                            if (tStub != null) {
                                Object[] rescueEntry;
                                synchronized (sRescueByTransition) {
                                    rescueEntry = sRescueByTransition.remove(tStub);
                                }
                                if (rescueEntry != null && rescueEntry.length > 1
                                        && rescueEntry[1] instanceof SurfaceControl) {
                                    ssHideAndDetach((SurfaceControl) rescueEntry[1],
                                            "SS onAbort rescue hide+detach");
                                }
                                SurfaceControl openLeash;
                                synchronized (sOpenElementLeashByTransition) {
                                    openLeash = sOpenElementLeashByTransition.remove(tStub);
                                }
                                Object[] closeInfo;
                                synchronized (sCloseElementInfoByTransition) {
                                    closeInfo = sCloseElementInfoByTransition.remove(tStub);
                                }
                                if (closeInfo != null) {
                                    scheduleCloseElementCleanup(closeInfo);
                                } else if (openLeash != null && openLeash.isValid() && !isLeashInActiveClose(openLeash)) {
                                    ssHideAndDetach(openLeash, "SS onAbort OPEN hide+detach");
                                }
                            }
                        } catch (Throwable t) {
                            log("SS onAbort hook err " + t);
                        }
                    }
                });
                log("SS hooked TransitionController.onAbort");
            }
        } catch (Throwable t) {
            log("SS TransitionController.onAbort hook failed " + t);
        }

        try {
            Class<?> atmsCls = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.ActivityTaskManagerService", lp.classLoader);
            if (atmsCls != null) {
                XposedBridge.hookAllMethods(atmsCls, "getInputConsumerEnabled", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (sPaCloseBypassInput && isPaCloseBypassActive()) {
                            int tok = sBypassLogToken;
                            if (sLoggedConsumerBypassToken != tok) {
                                sLoggedConsumerBypassToken = tok;
                                log("SS bypass hit: getInputConsumerEnabled=false");
                            }
                            param.setResult(Boolean.FALSE);
                        }
                    }
                });
                log("SS hooked ActivityTaskManagerService.getInputConsumerEnabled");
            }
        } catch (Throwable t) {
            log("SS getInputConsumerEnabled hook failed " + t);
        }

        try {
            Class<?> wsCls = XposedHelpers.findClassIfExists(
                    "com.android.server.wm.WindowState", lp.classLoader);
            if (wsCls != null) {
                XposedBridge.hookAllMethods(wsCls, "canReceiveTouchInput", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!sPaCloseBypassInput || !isPaCloseBypassActive()) return;
                        if (isPaBypassBlockedWindow(param.thisObject)) {
                            int tok = sBypassLogToken;
                            if (sLoggedWinBypassToken != tok) {
                                sLoggedWinBypassToken = tok;
                                log("SS bypass hit: blocked touch on " + str(param.thisObject));
                            }
                            param.setResult(Boolean.FALSE);
                        }
                    }
                });
                log("SS hooked WindowState.canReceiveTouchInput");

                XposedBridge.hookAllMethods(wsCls, "getTouchOcclusionMode", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (!sPaCloseBypassInput || !isPaCloseBypassActive()) return;
                        if (isPaBypassBlockedWindow(param.thisObject)) {
                            param.setResult(Integer.valueOf(2));
                        }
                    }
                });
                log("SS hooked WindowState.getTouchOcclusionMode");

                Class<?> consumerCls = XposedHelpers.findClassIfExists(
                        "com.android.server.wm.InputMonitor$UpdateInputForAllWindowsConsumer",
                        lp.classLoader);
                if (consumerCls != null) {
                    final ThreadLocal<Object> savedR2RIm = new ThreadLocal<>();
                    XposedHelpers.findAndHookMethod(consumerCls, "accept", wsCls, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            savedR2RIm.remove();
                            if (!sPaCloseBypassInput || !isPaCloseBypassActive()) return;
                            try {
                                Object ws = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                                if (!isPaBypassBlockedWindow(ws)) return;
                                Object im = XposedHelpers.getObjectField(param.thisObject, "this$0");
                                if (im != null && Boolean.TRUE.equals(
                                        XposedHelpers.getObjectField(im, "mIsRemoteToRecent"))) {
                                    XposedHelpers.setObjectField(im, "mIsRemoteToRecent", Boolean.FALSE);
                                    savedR2RIm.set(im);
                                }
                            } catch (Throwable ignored) {
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Object im = savedR2RIm.get();
                            if (im != null) {
                                savedR2RIm.remove();
                                try {
                                    XposedHelpers.setObjectField(im, "mIsRemoteToRecent", Boolean.TRUE);
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    });
                    log("SS hooked InputMonitor$UpdateInputForAllWindowsConsumer.accept");
                }
            }
        } catch (Throwable t) {
            log("SS WindowState/InputMonitor hook failed " + t);
        }

        try {
            Class<?> imsCls = XposedHelpers.findClassIfExists(
                    "com.android.server.input.InputManagerService", lp.classLoader);
            if (imsCls != null) {
                XposedBridge.hookAllMethods(imsCls, "pilferPointersInternal", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (sPaCloseBypassInput && isPaCloseBypassActive()) {
                            Object tok = (param.args != null && param.args.length > 0) ? param.args[0] : null;
                            log("SS pilferPointers during PA close bypass token=" + tok
                                    + " callingPid=" + Binder.getCallingPid());
                        }
                    }
                });
                log("SS hooked InputManagerService.pilferPointersInternal");
            }
        } catch (Throwable t) {
            log("SS pilferPointers hook failed " + t);
        }
    }

    // ═════════════════════════════════════════════════════════════════════════════
    // 3) SystemUI / WMShell
    // ═════════════════════════════════════════════════════════════════════════════

    static volatile Object sRecentsHandler;
    static volatile Binder sShellCancelBinder;
    static volatile boolean sShellCancelRegistered;
    static volatile long sLastShellRegAt;

    static void ensureShellCancelRegistered(boolean force) {
        if (!force && sShellCancelRegistered
                && (SystemClock.uptimeMillis() - sLastShellRegAt) < 10000L) {
            return;
        }
        try {
            if (sShellCancelBinder == null) {
                sShellCancelBinder = new Binder() {
                    @Override
                    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                            throws RemoteException {
                        if (code == 1) {
                            try {
                                data.enforceInterface(IPC_IFACE_SHELL);
                                final IBinder token = data.readStrongBinder();
                                final String reason = data.readString();
                                cancelRecentsInShell(token, reason);
                            } catch (Throwable t) {
                                log("SHELL cancel binder onTransact err " + Log.getStackTraceString(t));
                            }
                            return true;
                        }
                        return super.onTransact(code, data, reply, flags);
                    }
                };
            }
            IBinder wm = getWindowServiceBinder();
            if (wm == null) return;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            boolean confirmed = false;
            try {
                data.writeInterfaceToken(IPC_IFACE_WMS);
                data.writeStrongBinder(sShellCancelBinder);
                boolean ok = wm.transact(CODE_REGISTER_SHELL_CANCEL, data, reply, 0);
                if (ok) {
                    reply.readException();
                    confirmed = (reply.readInt() == 1);
                }
            } finally {
                data.recycle();
                reply.recycle();
            }
            if (confirmed) {
                if (!sShellCancelRegistered) {
                    log("SysUI registered Shell cancel binder ok");
                }
                sShellCancelRegistered = true;
                sLastShellRegAt = SystemClock.uptimeMillis();
            } else {
                sShellCancelRegistered = false;
            }
        } catch (Throwable t) {
            sShellCancelRegistered = false;
            log("SysUI register Shell cancel err " + t);
        }
    }

    static void cancelRecentsInShell(final IBinder token, final String reason) {
        final Object handler = sRecentsHandler;
        if (handler == null) {
            log("SHELL cancel skipped: sRecentsHandler null");
            return;
        }
        try {
            Object executor = XposedHelpers.getObjectField(handler, "mExecutor");
            if (executor == null) {
                log("SHELL cancel skipped: mExecutor null");
                return;
            }
            XposedHelpers.callMethod(executor, "execute", new Runnable() {
                @Override
                public void run() {
                    try {
                        Object ctrl = (token != null)
                                ? XposedHelpers.callMethod(handler, "findController", token)
                                : null;
                        if (ctrl == null) {
                            ctrl = XposedHelpers.callMethod(handler, "findControllerForDisplay", 0);
                        }
                        if (ctrl == null) {
                            log("SHELL cancel: controller already gone token=" + token
                                    + " reason=" + reason);
                            return;
                        }
                        String r = (reason != null && !reason.isEmpty()) ? reason : "pa_touch_interrupt";
                        XposedHelpers.callMethod(ctrl, "cancel", Boolean.TRUE, Boolean.FALSE, r);
                        log("SHELL cancel invoked toHome=true reason=" + r + " ctrl=" + ctrl);
                    } catch (Throwable t) {
                        log("SHELL cancel exec err " + Log.getStackTraceString(t));
                    }
                }
            });
        } catch (Throwable t) {
            log("SHELL cancel err " + Log.getStackTraceString(t));
        }
    }

    private void hookSystemUi(final XC_LoadPackage.LoadPackageParam lp) {
        log("systemui loaded");
        try {
            Class<?> recentsCls = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.recents.RecentsTransitionHandler", lp.classLoader);
            if (recentsCls == null) {
                log("SysUI: RecentsTransitionHandler not found");
            } else {
                XC_MethodHook captureHandlerHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        sRecentsHandler = param.thisObject;
                        ensureShellCancelRegistered(false);
                    }
                };
                XposedBridge.hookAllMethods(recentsCls, "onInit", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        sRecentsHandler = param.thisObject;
                        ensureShellCancelRegistered(true);
                    }
                });
                XposedBridge.hookAllMethods(recentsCls, "startAnimation", captureHandlerHook);
                XposedBridge.hookAllMethods(recentsCls, "startRecentsTransition", captureHandlerHook);
                XposedBridge.hookAllMethods(recentsCls, "startRealRecentsTransition", captureHandlerHook);
                XposedBridge.hookAllMethods(recentsCls, "mergeAnimation", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object info = null;
                            for (Object a : param.args) {
                                if (a != null && a.getClass().getName().equals("android.window.TransitionInfo")) {
                                    info = a;
                                    break;
                                }
                            }
                            log("SHELL mergeAnimation infoChanges=" + changesOf(info));
                        } catch (Throwable t) {
                            log("SHELL mergeAnimation err " + t);
                        }
                    }
                });
                log("SysUI hooked RecentsTransitionHandler (+mergeAnimation)");
            }
        } catch (Throwable t) {
            log("SysUI RecentsTransitionHandler hook failed " + t);
        }

        ensureShellCancelRegistered(true);

        try {
            Class<?> rth = XposedHelpers.findClassIfExists(
                    "com.android.wm.shell.transition.RemoteTransitionHandler", lp.classLoader);
            if (rth == null) {
                log("SysUI: RemoteTransitionHandler not found");
                return;
            }
            XposedBridge.hookAllMethods(rth, "overrideRemoteToRecentsIfSet", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object info = null;
                        for (Object a : param.args) {
                            if (a != null && a.getClass().getName().equals("android.window.TransitionInfo")) {
                                info = a;
                                break;
                            }
                        }
                        Object res = param.getResult();
                        log("SHELL filter: matched=" + (res != null)
                                + (res != null ? (" dbg=" + XposedHelpers.callMethod(res, "getDebugName")) : "")
                                + " infoChanges=" + changesOf(info));
                    } catch (Throwable t) {
                        log("SHELL filter err " + t);
                    }
                }
            });
            log("SysUI hooked overrideRemoteToRecentsIfSet");

            XposedBridge.hookAllMethods(rth, "startAnimation", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object info = null;
                        for (Object a : param.args) {
                            if (a != null && a.getClass().getName().equals("android.window.TransitionInfo")) {
                                info = a;
                                break;
                            }
                        }
                        if (info != null) log("SHELL startAnimation " + changesOf(info));
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            log("SysUI hook failed " + t);
        }
    }

    static String changesOf(Object info) {
        if (info == null) return "null";
        try {
            List<?> chs = (List<?>) XposedHelpers.callMethod(info, "getChanges");
            StringBuilder sb = new StringBuilder("n=").append(chs == null ? -1 : chs.size()).append("{");
            if (chs != null) {
                for (Object ch : chs) {
                    int f = (Integer) XposedHelpers.callMethod(ch, "getFlags");
                    sb.append("mode=").append(XposedHelpers.callMethod(ch, "getMode"))
                            .append(",flags=0x").append(Integer.toHexString(f))
                            .append((f & 0x80000000) != 0 ? "(ELEMENT)" : "")
                            .append("; ");
                }
            }
            return sb.append("}").toString();
        } catch (Throwable t) {
            return "err " + t;
        }
    }

    // ── SurfaceControl.Transaction 反射 ──

    private static final java.util.HashMap<String, Method> sTxM = new java.util.HashMap<>();

    static void txn(Object tr, String name, Class<?>[] types, Object... args) {
        try {
            String key = name + types.length;
            Method m = sTxM.get(key);
            if (m == null) {
                m = SurfaceControl.Transaction.class.getMethod(name, types);
                m.setAccessible(true);
                sTxM.put(key, m);
            }
            m.invoke(tr, args);
        } catch (Throwable t) {
            log("txn " + name + " err " + t);
        }
    }
    /** 热重载前调用：把持有的 SurfaceControl 收干净，避免留下消不掉的叠层。 */
    public static void releaseForHotReload() {
        try {
            hideNow(sActiveSurface);
        } catch (Throwable ignored) {
        }
        try {
            restoreSourceCard();
        } catch (Throwable ignored) {
        }
        try {
            releaseAllSurfaces();
        } catch (Throwable ignored) {
        }
        try {
            clearPaCloseState("hotReload", false);
        } catch (Throwable ignored) {
        }
        sActiveSurface = null;
        sCloseAnimActive = false;
        sActiveCloseBinder = null;
        sJustRestoredCard = null;
        sJustRestoredDownTime = -1L;
        sDelayedPreCapDownTime = -1L;
        sShellCancelRegistered = false;
        sLastShellRegAt = 0L;
        sShellCancelCallback = null;
        sRecentsHandler = null;
        sShellCancelBinder = null;
        sWmsInstance = null;
        sWmLoader = null;
        sLoggedTrustedOk = false;
        sPaCloseInterruptedToken = null;
        sBypassLogToken = 0;
        sLoggedConsumerBypassToken = -1;
        sLoggedWinBypassToken = -1;
        synchronized (sOpenElementLeashByTransition) {
            sOpenElementLeashByTransition.clear();
        }
        synchronized (sCloseElementInfoByTransition) {
            sCloseElementInfoByTransition.clear();
        }
        synchronized (sRescueByTransition) {
            sRescueByTransition.clear();
        }
        synchronized (sEstTasks) {
            sEstTasks.clear();
        }
    }
}
