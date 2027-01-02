package dev.paanimprobe.compat;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;

/** 纯反射实现的 XposedHelpers 兼容层（不依赖旧 Xposed API）。 */
public final class XposedHelpers {

    private static final Map<String, Method> METHOD_CACHE = new HashMap<>();
    private static final Map<String, Field> FIELD_CACHE = new HashMap<>();

    private XposedHelpers() {
    }

    public static Class<?> findClass(String name, ClassLoader classLoader) throws ClassNotFoundException {
        if (classLoader != null) {
            return Class.forName(name, false, classLoader);
        }
        return Class.forName(name);
    }

    public static Class<?> findClassIfExists(String name, ClassLoader classLoader) {
        try {
            return findClass(name, classLoader);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 兼容经典 Xposed：也支持 (String className, ClassLoader loader, String methodName, ...)。 */
    public static void findAndHookMethod(String className, ClassLoader loader,
                                         String methodName, Object... parameterTypesAndCallback) {
        Class<?> clazz = findClassIfExists(className, loader);
        findAndHookMethod(clazz, methodName, parameterTypesAndCallback);
    }

    /** 参数依次是 类、方法名、(可选)参数类型..., XC_MethodHook。 */
    public static void findAndHookMethod(Class<?> clazz, String methodName, Object... parameterTypesAndCallback) {
        if (clazz == null) {
            XposedBridge.log("findAndHookMethod: class null for " + methodName);
            return;
        }
        XC_MethodHook callback = null;
        int typeCount = parameterTypesAndCallback == null ? 0 : parameterTypesAndCallback.length;
        if (typeCount > 0 && parameterTypesAndCallback[typeCount - 1] instanceof XC_MethodHook) {
            callback = (XC_MethodHook) parameterTypesAndCallback[typeCount - 1];
            typeCount--;
        }
        Class<?>[] types = new Class<?>[typeCount];
        for (int i = 0; i < typeCount; i++) {
            Object o = parameterTypesAndCallback[i];
            types[i] = (o instanceof Class) ? (Class<?>) o : (Class<?>) o.getClass();
        }
        try {
            Method method = clazz.getDeclaredMethod(methodName, types);
            XposedBridge.hookMethod(method, callback);
        } catch (Throwable t) {
            XposedBridge.log("findAndHookMethod failed " + clazz.getName() + "#" + methodName + ": " + t);
        }
    }

    public static Object getObjectField(Object obj, String fieldName) {
        if (obj == null) return null;
        Field f = field(obj.getClass(), fieldName);
        try {
            return f.get(obj);
        } catch (Throwable t) {
            throw new IllegalStateException("get field " + fieldName + " failed", t);
        }
    }

    public static boolean getBooleanField(Object obj, String fieldName) {
        Object v = getObjectField(obj, fieldName);
        return v instanceof Boolean && (Boolean) v;
    }

    public static void setBooleanField(Object obj, String fieldName, boolean value) {
        setObjectField(obj, fieldName, Boolean.valueOf(value));
    }

    public static void setObjectField(Object obj, String fieldName, Object value) {
        if (obj == null) return;
        Field f = field(obj.getClass(), fieldName);
        try {
            f.set(obj, value);
        } catch (Throwable t) {
            throw new IllegalStateException("set field " + fieldName + " failed", t);
        }
    }

    public static Object getStaticObjectField(Class<?> clazz, String fieldName) {
        Field f = field(clazz, fieldName);
        try {
            return f.get(null);
        } catch (Throwable t) {
            throw new IllegalStateException("get static field " + fieldName + " failed", t);
        }
    }

    private static Field field(Class<?> clazz, String name) {
        String key = clazz.getName() + "#" + name;
        Field cached = FIELD_CACHE.get(key);
        if (cached != null) return cached;
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                FIELD_CACHE.put(key, f);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new IllegalStateException("no field " + name + " in " + clazz.getName());
    }

    public static Object callMethod(Object obj, String name, Object... args) {
        if (obj == null) return null;
        return invoke(resolve(obj.getClass(), name, args, false), obj, args);
    }

    public static Object callStaticMethod(Class<?> clazz, String name, Object... args) {
        if (clazz == null) return null;
        return invoke(resolve(clazz, name, args, true), null, args);
    }

    public static Object newInstance(Class<?> clazz, Object... args) {
        try {
            Constructor<?> ctor = resolveCtor(clazz, args);
            ctor.setAccessible(true);
            return ctor.newInstance(args);
        } catch (Throwable t) {
            throw new IllegalStateException("newInstance " + clazz.getName() + " failed", t);
        }
    }

    private static Object invoke(Method method, Object receiver, Object[] args) {
        try {
            method.setAccessible(true);
            return method.invoke(receiver, args);
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            throw new RuntimeException("invoke " + method + " failed: " + cause, cause);
        }
    }

    private static Method resolve(Class<?> clazz, String name, Object[] args, boolean staticOnly) {
        int argc = args == null ? 0 : args.length;
        String key = clazz.getName() + "#" + name + "/" + argc
                + (staticOnly ? "/S" : "/V");
        Method cached = METHOD_CACHE.get(key);
        if (cached != null && matches(cached, args)) return cached;
        Method fallback = null;
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name)) continue;
                if (m.getParameterCount() != argc) continue;
                if (staticOnly && !Modifier.isStatic(m.getModifiers())) continue;
                if (!staticOnly && Modifier.isStatic(m.getModifiers())) continue;
                if (matches(m, args)) {
                    METHOD_CACHE.put(key, m);
                    return m;
                }
                if (fallback == null) fallback = m;
            }
        }
        if (fallback != null) {
            METHOD_CACHE.put(key, fallback);
            return fallback;
        }
        throw new IllegalStateException("no method " + clazz.getName() + "#" + name + "/" + argc);
    }

    private static Constructor<?> resolveCtor(Class<?> clazz, Object[] args) {
        int argc = args == null ? 0 : args.length;
        Constructor<?> fallback = null;
        for (Constructor<?> ctor : clazz.getDeclaredConstructors()) {
            if (ctor.getParameterCount() != argc) continue;
            if (matches(ctor.getParameterTypes(), args)) return ctor;
            if (fallback == null) fallback = ctor;
        }
        if (fallback != null) return fallback;
        throw new IllegalStateException("no ctor " + clazz.getName() + "/" + argc);
    }

    private static boolean matches(Method method, Object[] args) {
        return matches(method.getParameterTypes(), args);
    }

    private static boolean matches(Class<?>[] types, Object[] args) {
        if (args == null) return types.length == 0;
        for (int i = 0; i < types.length; i++) {
            Class<?> t = types[i];
            Object a = args[i];
            if (a == null) {
                if (t.isPrimitive()) return false;
                continue;
            }
            Class<?> boxed = box(t);
            if (!boxed.isInstance(a)) return false;
        }
        return true;
    }

    private static Class<?> box(Class<?> t) {
        if (!t.isPrimitive()) return t;
        if (t == int.class) return Integer.class;
        if (t == long.class) return Long.class;
        if (t == float.class) return Float.class;
        if (t == double.class) return Double.class;
        if (t == boolean.class) return Boolean.class;
        if (t == byte.class) return Byte.class;
        if (t == short.class) return Short.class;
        if (t == char.class) return Character.class;
        return t;
    }
}
