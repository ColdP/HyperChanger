// SPDX-License-Identifier: AGPL-3.0-or-later
package btm.m.os4.systemuihook

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/** Shared by control center layout and media transitions. ClassValue isolates plugin loaders. */
internal object ControlCenterAccess {
    private val fields = object : ClassValue<ConcurrentHashMap<String, Optional<Field>>>() {
        override fun computeValue(type: Class<*>) = ConcurrentHashMap<String, Optional<Field>>()
    }

    private val methods = object : ClassValue<Map<String, List<Method>>>() {
        override fun computeValue(type: Class<*>) = type.declaredMethods.groupBy { it.name }
    }

    fun findField(clazz: Class<*>, name: String): Field? {
        val cache = fields.get(clazz)
        val cached = cache[name] ?: cache.computeIfAbsent(name) {
            Optional.ofNullable(generateSequence(clazz) { it.superclass }.firstNotNullOfOrNull { type ->
                runCatching { type.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            })
        }
        return cached.orElse(null)
    }

    fun field(target: Any?, name: String): Any? =
        target?.let { findField(it.javaClass, name)?.get(it) }

    // Keep subclass-first lookup and the plugin's overload order. Only expose the selected method.
    @Suppress("DEPRECATION")
    private inline fun findMethod(clazz: Class<*>, name: String, matches: (Method) -> Boolean): Method? {
        var type: Class<*>? = clazz
        while (type != null) {
            val candidates = methods.get(type)[name]
            if (candidates != null) {
                for (i in candidates.indices) {
                    val method = candidates[i]
                    if (matches(method)) {
                        if (!method.isAccessible) method.isAccessible = true
                        return method
                    }
                }
            }
            type = type.superclass
        }
        return null
    }

    fun method(clazz: Class<*>, name: String, count: Int): Method? =
        findMethod(clazz, name) { it.parameterCount == count }

    fun mediaTimeSetter(clazz: Class<*>): Method? = findMethod(clazz, "setMediaTime") {
        it.parameterCount == 1 && it.parameterTypes[0] == Long::class.javaPrimitiveType
    }

    fun call(target: Any?, name: String): Any? =
        target?.let { method(it.javaClass, name, 0)?.invoke(it) }

    fun call(target: Any?, name: String, vararg args: Any): Any? {
        target ?: return null
        val method = findMethod(target.javaClass, name) { candidate ->
            if (candidate.parameterCount != args.size) return@findMethod false
            val types = candidate.parameterTypes
            args.indices.all { i ->
                val type = types[i]
                val arg = args[i]
                type.isInstance(arg) ||
                    (type == Int::class.javaPrimitiveType && arg is Int) ||
                    (type == Long::class.javaPrimitiveType && arg is Long) ||
                    (type == Float::class.javaPrimitiveType && arg is Float) ||
                    (type == Boolean::class.javaPrimitiveType && arg is Boolean)
            }
        }
        return method?.invoke(target, *args)
    }
}
