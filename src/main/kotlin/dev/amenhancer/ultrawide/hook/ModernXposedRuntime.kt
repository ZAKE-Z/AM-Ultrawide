package dev.amenhancer.ultrawide.hook

import android.util.Log
import dev.amenhancer.plugin.api.PluginCall
import dev.amenhancer.plugin.api.PluginContext
import dev.amenhancer.plugin.api.PluginHook
import dev.amenhancer.plugin.api.PluginHooks
import java.lang.reflect.Executable
import java.util.Collections
import java.util.IdentityHashMap

/**
 * AM++ 插件形态的 Hook 运行时。
 *
 * 保持与独立模块版完全一致的 [ModernMethodHook] 门面 API（下游 30+ 个 Hook 文件零改动），
 * 物理层改为 AM++ SDK v2 的 [PluginHooks]：非独占 hook、默认优先级，注册记录由
 * AM++ 插件运行时自行登记用于冲突分析。
 *
 * 回调全程容错：任何 Hook 回调异常只记录日志并保留原方法行为，绝不向上抛出——
 * 插件运行时会因回调异常直接关闭整个插件。
 */
abstract class ModernMethodHook {
    open fun beforeHookedMethod(param: MethodHookParam) = Unit
    open fun afterHookedMethod(param: MethodHookParam) = Unit

    class MethodHookParam internal constructor(
        val method: Executable,
        val thisObject: Any?,
        val args: Array<Any?>,
    ) {
        val extras = mutableMapOf<String, Any?>()
        private var returnEarly = false
        private var resultValue: Any? = null
        private var throwableValue: Throwable? = null

        var result: Any?
            get() = resultValue
            set(value) {
                resultValue = value
                throwableValue = null
                returnEarly = true
            }

        var throwable: Throwable?
            get() = throwableValue
            set(value) {
                throwableValue = value
                if (value != null) returnEarly = true
            }

        internal fun shouldReturnEarly(): Boolean = returnEarly

        /** 直接写入原方法真实结果/异常（不触发 returnEarly），供 after 阶段读取。 */
        internal fun assignOutcome(result: Any?, error: Throwable?) {
            resultValue = result
            throwableValue = error
        }

        internal fun setInvocationResult(value: Any?) {
            resultValue = value
        }

        /** 把 param 的最终状态提交回 [PluginCall]（参数改动因共享数组已自动提交）。 */
        internal fun commitInto(call: PluginCall) {
            if (throwableValue != null) {
                call.throwException(throwableValue!!)
            } else if (returnEarly) {
                call.returnResult(resultValue)
            }
        }
    }
}

object ModernXposedRuntime {
    private const val TAG = "AMUltrawide"

    @Volatile
    private var hooks: PluginHooks? = null

    @Volatile
    private var pluginContext: PluginContext? = null

    /** 同一次调用内 before/after 共享的 param（保住 extras 语义）。 */
    private val activeParams: MutableMap<PluginCall, ModernMethodHook.MethodHookParam> =
        Collections.synchronizedMap(IdentityHashMap<PluginCall, ModernMethodHook.MethodHookParam>())

    fun attach(context: PluginContext) {
        CachedMethods.clear()
        pluginContext = context
        hooks = context.hooks
    }

    fun pluginHostVersion(): String = pluginContext?.hostVersionName.orEmpty()

    fun hookMethod(
        executable: Executable,
        callback: ModernMethodHook,
        scope: HookRegistrationScope? = null,
        recordBuiltin: Boolean = true,
    ): Boolean {
        val activeHooks = hooks ?: error("Modern Xposed runtime is not attached to a plugin context")
        val registration = activeHooks.hook(executable, PluginHooks.PRIORITY_DEFAULT, false, object : PluginHook {
            override fun before(call: PluginCall) {
                val argsSnapshot = call.arguments.copyOf()
                val param = ModernMethodHook.MethodHookParam(
                    method = executable,
                    thisObject = call.receiver,
                    args = call.arguments,
                )
                activeParams[call] = param
                runCatching { callback.beforeHookedMethod(param) }
                    .onFailure { error ->
                        log("hook before callback failed; keeping original behavior: $executable", error)
                        argsSnapshot.copyInto(call.arguments)
                        activeParams.remove(call)
                        return
                    }
                if (param.shouldReturnEarly()) param.commitInto(call)
            }

            override fun after(call: PluginCall) {
                val argsSnapshot = call.arguments.copyOf()
                val param = activeParams.remove(call) ?: ModernMethodHook.MethodHookParam(
                    method = executable,
                    thisObject = call.receiver,
                    args = call.arguments,
                )
                if (!param.shouldReturnEarly()) param.assignOutcome(call.result, call.throwable)
                runCatching { callback.afterHookedMethod(param) }
                    .onFailure { error ->
                        log("hook after callback failed; keeping current outcome: $executable", error)
                        argsSnapshot.copyInto(call.arguments)
                        return
                    }
                if (param.shouldReturnEarly() || param.throwable != null) param.commitInto(call)
            }
        })
        scope?.onClose { runCatching { registration.close() } }
        if (recordBuiltin) {
            val record = HookRegistrations.register(
                "AM++UW: ${callback.javaClass.name}",
                false,
                target = executable,
                retained = { scope == null || !scope.isClosed },
            )
            scope?.onClose { record.close() }
        }
        return true
    }

    fun hookAllMethods(type: Class<*>, name: String, callback: ModernMethodHook, scope: HookRegistrationScope? = null): Set<Executable> =
        type.declaredMethods
            .filter { it.name == name }
            .onEach { hookMethod(it, callback, scope) }
            .toSet()

    /** Compatibility entry point; native adapters resolve explicit member contracts. */
    fun callMethod(receiver: Any, name: String, vararg args: Any?): Any? {
        return CachedMethods.callLegacy(receiver, name, *args)
    }

    fun deoptimize(target: Executable): Boolean =
        runCatching { hooks?.deoptimize(target) ?: false }.getOrDefault(false)

    fun log(message: String, error: Throwable? = null) {
        val context = pluginContext
        DiagnosticsState.appendLog(
            if (error != null) "$message ← ${error.javaClass.simpleName}: ${error.message.orEmpty()}" else message,
        )
        if (context != null) {
            context.log(message, error)
        } else if (error == null) {
            Log.i(TAG, message)
        } else {
            Log.e(TAG, message, error)
        }
    }
}
