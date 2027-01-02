package dev.paanimprobe.compat;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import io.github.libxposed.api.XposedInterface;

/** libxposed API 102 上的 XposedBridge 兼容层：统一安装/卸载 hook，并保留 before/after 语义。 */
public final class XposedBridge {

    public static final String TAG = "PaV14E";

    private static volatile XposedInterface sApi;
    private static final List<XposedInterface.HookHandle> sHandles = new ArrayList<>();
    private static int sHookSeq;

    private XposedBridge() {
    }

    public static void install(XposedInterface api) {
        sApi = api;
    }

    public static void log(String message) {
        XposedInterface api = sApi;
        if (api == null) {
            Log.i(TAG, message);
            return;
        }
        try {
            api.log(Log.INFO, TAG, message);
        } catch (Throwable t) {
            Log.i(TAG, message);
        }
    }

    /** 卸载当前模块安装的所有 hook；热重载前调用。 */
    public static void unhookAll() {
        List<XposedInterface.HookHandle> copy;
        synchronized (sHandles) {
            copy = new ArrayList<>(sHandles);
            sHandles.clear();
        }
        for (XposedInterface.HookHandle handle : copy) {
            try {
                handle.unhook();
            } catch (Throwable ignored) {
            }
        }
        log("unhooked " + copy.size() + " hooks");
    }

    public static int hookCount() {
        synchronized (sHandles) {
            return sHandles.size();
        }
    }

    public static void hookAllMethods(Class<?> clazz, String methodName, XC_MethodHook callback) {
        if (clazz == null) return;
        int installed = 0;
        for (Class<?> c = clazz; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(methodName)) continue;
                if (hookMethod(m, callback)) installed++;
            }
            if (installed > 0) break;
            if ("java.lang.Object".equals(c.getName())) break;
        }
    }

    public static void hookAllConstructors(Class<?> clazz, XC_MethodHook callback) {
        if (clazz == null) return;
        for (Constructor<?> ctor : clazz.getDeclaredConstructors()) {
            hookExecutable(ctor, callback);
        }
    }

    public static boolean hookMethod(Method method, XC_MethodHook callback) {
        return hookExecutable(method, callback);
    }

    private static boolean hookExecutable(Executable executable, XC_MethodHook callback) {
        XposedInterface api = sApi;
        if (api == null || executable == null) return false;
        try {
            executable.setAccessible(true);
            final XC_MethodHook cb = callback;
            String id = "pa14e_" + (++sHookSeq) + "_" + executable.getName();
            XposedInterface.HookHandle handle = api.hook(executable)
                    .setId(id)
                    .intercept(new XposedInterface.Hooker() {
                        @Override
                        public Object intercept(XposedInterface.Chain chain) throws Throwable {
                            return dispatch(chain, cb);
                        }
                    });
            synchronized (sHandles) {
                sHandles.add(handle);
            }
            return true;
        } catch (Throwable t) {
            log("hook " + executable + " failed: " + t);
            return false;
        }
    }

    private static Object dispatch(XposedInterface.Chain chain, XC_MethodHook cb) throws Throwable {
        XC_MethodHook.MethodHookParam param = new XC_MethodHook.MethodHookParam(chain);
        Object[] before = param.args == null ? null : param.args.clone();
        try {
            cb.beforeHookedMethod(param);
        } catch (Throwable t) {
            log("before error " + chain.getExecutable() + ": " + t);
        }
        Object result;
        if (param.isResultSet()) {
            result = param.getResult();
        } else {
            Object[] args = param.args;
            if (args != null && before != null && !Arrays.equals(args, before)) {
                result = chain.proceed(args);
            } else {
                result = chain.proceed();
            }
            param.applyProceedResult(result);
        }
        try {
            cb.afterHookedMethod(param);
        } catch (Throwable t) {
            log("after error " + chain.getExecutable() + ": " + t);
        }
        return param.isResultSet() ? param.getResult() : result;
    }
}
