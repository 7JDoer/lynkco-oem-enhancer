package com.cardesk.launcher.core

import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * 车机私有 SDK / Binder 动态代理安全封装：
 *
 * 1. 自动处理 `Object.equals` / `hashCode` / `toString`，避免车机 SDK 将回调放进集合判等时对 `null` 拆箱触发 `NullPointerException`；
 * 2. 顶层捕获全部 `Throwable`（含 `Error` / `LinkageError` / `DeadObjectException` / `BadParcelableException`），绝不向车机 `AdaptAPI` / `CarService` / `MediaCenter` / `ActivityView` 线程抛异常；
 * 3. 当回调返回 `null` 但目标方法签名要求 JVM 原始值类型（`boolean` / `int` / `long` / `float` / `double` 等）时，自动回退对应零值，彻底杜绝代理拆箱空指针。
 */
object SafeProxy {

    fun defaultReturnValue(returnType: Class<*>?): Any? = when (returnType) {
        java.lang.Boolean.TYPE -> false
        Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        java.lang.Byte.TYPE -> 0.toByte()
        java.lang.Short.TYPE -> 0.toShort()
        Character.TYPE -> '\u0000'
        else -> null
    }

    fun create(
        iface: Class<*>,
        tag: String = LogTags.VEHICLE,
        label: String = iface.simpleName,
        block: (method: Method, args: Array<out Any?>?) -> Any?,
    ): Any = create(iface.classLoader, arrayOf(iface), tag, label) { _, method, args ->
        block(method, args)
    }

    fun create(
        loader: ClassLoader?,
        interfaces: Array<out Class<*>>,
        tag: String = LogTags.VEHICLE,
        label: String = interfaces.firstOrNull()?.simpleName ?: "Proxy",
        block: (proxy: Any, method: Method, args: Array<out Any?>?) -> Any?,
    ): Any {
        val effectiveLoader = loader ?: SafeProxy::class.java.classLoader
        val handler = InvocationHandler { proxy, method, args ->
            if (method == null) return@InvocationHandler null
            when (method.name) {
                "equals" -> if (method.parameterCount == 1) return@InvocationHandler (proxy === args?.firstOrNull())
                "hashCode" -> if (method.parameterCount == 0) return@InvocationHandler System.identityHashCode(proxy)
                "toString" -> if (method.parameterCount == 0) {
                    return@InvocationHandler "SafeProxy($label@${Integer.toHexString(System.identityHashCode(proxy))})"
                }
            }
            val result = try {
                block(proxy, method, args)
            } catch (t: Throwable) {
                Logx.w(tag, "动态代理回调异常已拦截($label.${method.name})", t)
                null
            }
            result ?: defaultReturnValue(method.returnType)
        }
        return Proxy.newProxyInstance(effectiveLoader, interfaces, handler)
    }
}
