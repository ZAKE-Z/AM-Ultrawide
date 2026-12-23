package dev.amenhancer.ultrawide.hook

import android.content.Context
import dev.amenhancer.plugin.api.PluginContext
import org.luckypray.dexkit.DexKitBridge

/**
 * 插件形态的 DexKit 加载。
 *
 * 独立模块版需要从模块 APK 手工抽取 `libdexkit.so`（extractNativeLibs=false 场景）；
 * 插件的 code.jar 由 AM++ 以插件 native 目录作为 librarySearchPath 加载，
 * `System.loadLibrary("dexkit")` 即可解析到插件自带的 `libdexkit.so`。
 */
internal object DexKitSupport {
    @Volatile
    private var loaded: Boolean = false

    private val loadLock = Any()

    @Volatile
    private var pluginContext: PluginContext? = null

    fun attachPlugin(context: PluginContext) {
        pluginContext = context
    }

    fun <T> withBridge(
        context: Context,
        classLoader: ClassLoader,
        block: (DexKitBridge) -> T,
    ): T {
        ensureLoaded()
        val bridge = runCatching {
            DexKitBridge.create(classLoader, true)
        }.getOrElse { firstError ->
            val sourceDir = context.applicationInfo?.sourceDir
                ?: throw firstError
            DexKitBridge.create(sourceDir)
        }
        return bridge.use { opened ->
            opened.setThreadNum(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            opened.setMaxConcurrentQueries(1)
            block(opened)
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(loadLock) {
            if (loaded) return
            val failures = ArrayList<Throwable>()
            // 首选：插件 native 目录（AM++ 已为插件 DexClassLoader 配置 librarySearchPath）。
            runCatching { System.loadLibrary("dexkit") }
                .onSuccess { loaded = true }
                .onFailure { failures += it }
            // 兜底：AM++ 模块可能已经加载过同名库（同 SONAME 去重），或宿主进程已存在。
            if (!loaded) {
                runCatching {
                    Class.forName("org.luckypray.dexkit.DexKitBridge")
                    System.loadLibrary("dexkit")
                }.onFailure { failures += it }
            }
            check(loaded) { "libdexkit.so unavailable: ${failures.joinToString { it.message.orEmpty() }}" }
        }
    }

    /**
     * 兼容旧调用方签名：独立模块版在此接收模块 APK/native 路径；插件形态下
     * native 库由插件目录自动解析，此方法仅保留时序语义。
     */
    fun initializeModulePaths(nativeLibDir: String?, apkPaths: List<String>) = Unit
}
