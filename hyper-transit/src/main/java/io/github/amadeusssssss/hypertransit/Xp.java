package io.github.amadeusssssss.hypertransit;

import android.content.SharedPreferences;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * Lightweight libxposed API 102 helper for HyperTransitIsland.
 */
public final class Xp {

    private static final String LOG_TAG = "HyperTransit";
    private static final int RING_CAP = 100;
    private static final ArrayDeque<String> RING = new ArrayDeque<>(RING_CAP);
    private static volatile XposedModule sModule;

    private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<String, Field>> FIELDS =
            new ConcurrentHashMap<>();

    private Xp() {
    }

    public static void attach(XposedModule module) {
        if (module != null) sModule = module;
    }

    public static XposedModule module() {
        XposedModule m = sModule;
        if (m == null) throw new IllegalStateException("XposedModule not attached");
        return m;
    }

    public static SharedPreferences prefs() {
        try {
            return module().getRemotePreferences(TransitContract.PREFS_NAME);
        } catch (Throwable t) {
            w("remote preferences unavailable: " + t);
            return null;
        }
    }

    public static void log(String msg) {
        write(Log.INFO, msg);
    }

    public static void d(String msg) {
        if (BuildConfig.DEBUG) write(Log.DEBUG, msg);
    }

    public static void w(String msg) {
        write(Log.WARN, msg);
    }

    private static void write(int priority, String msg) {
        remember(priority, msg);
        XposedModule m = sModule;
        if (m != null) {
            try {
                m.log(priority, LOG_TAG, msg);
                return;
            } catch (Throwable ignored) {
            }
        }
        Log.println(priority, LOG_TAG, msg);
    }

    private static void remember(int priority, String msg) {
        String level = priority == Log.WARN ? "W" : (priority == Log.DEBUG ? "D" : "I");
        String ts = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(new Date());
        String line = ts + " " + level + " " + msg;
        synchronized (RING) {
            if (RING.size() >= RING_CAP) RING.removeFirst();
            RING.addLast(line);
        }
    }

    public static String tail(String grep, int max) {
        List<String> snapshot;
        synchronized (RING) {
            snapshot = new ArrayList<>(RING);
        }
        String needle = grep == null ? "" : grep;
        int limit = max <= 0 ? RING_CAP : max;
        List<String> matched = new ArrayList<>();
        for (int i = snapshot.size() - 1; i >= 0 && matched.size() < limit; i--) {
            String line = snapshot.get(i);
            if (needle.isEmpty() || line.contains(needle)) {
                matched.add(line);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = matched.size() - 1; i >= 0; i--) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(matched.get(i));
        }
        return sb.toString();
    }

    public static Class<?> findClass(String name, ClassLoader loader) {
        try {
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("class not found: " + name, e);
        }
    }

    public static XposedInterface.HookHandle hook(String id, Executable target,
                                                  XposedInterface.Hooker hooker) {
        return module().hook(target).setId(id).intercept(hooker);
    }

    public static List<XposedInterface.HookHandle> hookAll(String id, Class<?> cls, String name,
                                                           XposedInterface.Hooker hooker) {
        List<XposedInterface.HookHandle> handles = new ArrayList<>();
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getName().equals(name)) {
                handles.add(hook(id + "#" + signature(m), m, hooker));
            }
        }
        if (handles.isEmpty()) {
            throw new IllegalArgumentException("no method " + cls.getName() + "." + name);
        }
        return handles;
    }

    public static List<XposedInterface.HookHandle> hookAllConstructors(
            String id, Class<?> cls, XposedInterface.Hooker hooker) {
        List<XposedInterface.HookHandle> handles = new ArrayList<>();
        for (Constructor<?> c : cls.getDeclaredConstructors()) {
            handles.add(hook(id + "#<init>(" + signature(c) + ")", c, hooker));
        }
        return handles;
    }

    public static String slug(String name) {
        StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (Character.isUpperCase(ch)) {
                if (sb.length() > 0) sb.append('_');
                sb.append(Character.toLowerCase(ch));
            } else {
                sb.append(ch);
            }
        }
        return sb.toString().toLowerCase(Locale.ROOT);
    }

    public static String signature(Executable e) {
        Class<?>[] params = e.getParameterTypes();
        if (params.length == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < params.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(params[i].getSimpleName());
        }
        return sb.toString();
    }

    private static Field findField(Object obj, String name) {
        for (Class<?> c = obj.getClass(); c != null; c = c.getSuperclass()) {
            ConcurrentHashMap<String, Field> byName = FIELDS.computeIfAbsent(c, cls -> {
                ConcurrentHashMap<String, Field> map = new ConcurrentHashMap<>();
                for (Field f : cls.getDeclaredFields()) {
                    try {
                        f.setAccessible(true);
                    } catch (Throwable ignored) {
                    }
                    map.put(f.getName(), f);
                }
                return map;
            });
            Field f = byName.get(name);
            if (f != null) return f;
        }
        throw new IllegalArgumentException("no field " + obj.getClass().getName() + "." + name);
    }

    public static Object getObjectField(Object obj, String name) {
        try {
            return findField(obj, name).get(obj);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void setObjectField(Object obj, String name, Object value) {
        try {
            findField(obj, name).set(obj, value);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Object callMethod(Object obj, String name, Object... args) {
        Method target = findMethod(obj.getClass(), name, args);
        try {
            return target.invoke(obj, args);
        } catch (ReflectiveOperationException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IllegalStateException(obj.getClass().getName() + "." + name + " threw", cause);
        }
    }

    private static Method findMethod(Class<?> cls, String name, Object[] args) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name)) continue;
                Class<?>[] params = m.getParameterTypes();
                if (params.length != args.length) continue;
                boolean match = true;
                for (int i = 0; i < params.length; i++) {
                    if (!isAssignable(params[i], args[i])) {
                        match = false;
                        break;
                    }
                }
                if (match) {
                    try {
                        m.setAccessible(true);
                    } catch (Throwable ignored) {
                    }
                    return m;
                }
            }
        }
        throw new IllegalArgumentException("no method " + cls.getName() + "." + name);
    }

    private static boolean isAssignable(Class<?> param, Object arg) {
        if (arg == null) return !param.isPrimitive();
        Class<?> argType = arg.getClass();
        if (param.isPrimitive()) {
            return boxed(param).isAssignableFrom(argType);
        }
        return param.isAssignableFrom(argType);
    }

    private static Class<?> boxed(Class<?> p) {
        if (p == int.class) return Integer.class;
        if (p == long.class) return Long.class;
        if (p == boolean.class) return Boolean.class;
        if (p == float.class) return Float.class;
        if (p == double.class) return Double.class;
        if (p == byte.class) return Byte.class;
        if (p == short.class) return Short.class;
        if (p == char.class) return Character.class;
        return p;
    }
}
