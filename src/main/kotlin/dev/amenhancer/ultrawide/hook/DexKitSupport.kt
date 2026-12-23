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

    internal fun ensureLoaded() {
        if (loaded) return
        synchronized(loadLock) {
            if (loaded) return
            val failures = ArrayList<String>()
            // 首选：借上游 AM++ 模块自己的三层加载管线。System.load 全部发生在模块类加载器
            // 的代码内，JNI 原生方法随之正确绑定到模块加载的 DexKitBridge 类
            // （父优先解析下我们引用的正是同一个类，绑定才有效）。
            runCatching { loadViaModuleRuntime() }
                .onSuccess {
                    loaded = true
                    ModernXposedRuntime.log("libdexkit loaded via AM++ module runtime")
                }
                .onFailure { failures += "module runtime: ${it.message}" }
            // 兜底：插件目录直载（JNI 关联到插件类加载器，通常绑定不到模块的 DexKitBridge）
            if (!loaded) {
                runCatching { System.loadLibrary("dexkit") }
                    .onSuccess { loaded = true }
                    .onFailure { failures += "plugin loadLibrary: ${it.message}" }
            }
            check(loaded) { "libdexkit.so unavailable: ${failures.joinToString("; ")}" }
        }
    }

    /**
     * 反射调用上游 AM++ 的 `AppleMusicDexKitResolver.ensureDexKitLoaded()`：
     * 依次尝试「安装期解包目录 / System.loadLibrary / 从模块 APK 抽取」三条路径，
     * 所有 System.load 都在 AM++ 模块类加载器的代码内执行。
     *
     * 注意：不能通过 PackageManager 获取模块包信息——Android 11+ 包可见性会拦截
     * （Apple Music 的清单不会声明可见 AM++）。模块 APK 路径改从模块类加载器的
     * pathList/dexElements 反射提取。
     */
    private fun loadViaModuleRuntime() {
        val application = pluginContext?.application
            ?: error("plugin context not attached")
        val hostClassLoader = pluginContext?.hostClassLoader
            ?: error("host classloader unavailable")
        val ourCl = DexKitSupport::class.java.classLoader
        val moduleCl = Class.forName("dev.amenhancer.module.hook.ModuleConstants", false, ourCl).classLoader
            ?: error("AM++ module classloader unreachable")
        val apkPaths = runCatching { extractApkPaths(moduleCl) }
            .onFailure { ModernXposedRuntime.log("module apk path extraction failed: ${it.message}") }
            .getOrDefault(emptyList())
        val resolverClass = Class.forName(
            "io.github.proify.lyricon.amprovider.xposed.AppleMusicDexKitResolver",
            false,
            ourCl,
        )
        val instance = resolverClass.getDeclaredConstructor(
            android.app.Application::class.java,
            ClassLoader::class.java,
            String::class.java,
            List::class.java,
        ).newInstance(application, hostClassLoader, "", apkPaths)
        val ensure = resolverClass.declaredMethods.firstOrNull { it.name == "ensureDexKitLoaded" }
            ?: error("ensureDexKitLoaded method not found")
        ensure.isAccessible = true
        ensure.invoke(instance)
    }

    /** 从 BaseDexClassLoader.pathList.dexElements 提取模块 APK 路径。 */
    private fun extractApkPaths(moduleCl: ClassLoader): List<String> {
        val pathList = moduleCl.javaClass.getDeclaredField("pathList")
            .apply { isAccessible = true }.get(moduleCl) ?: error("module pathList unavailable")
        val elements = pathList.javaClass.getDeclaredField("dexElements")
            .apply { isAccessible = true }.get(pathList) as Array<*>
        return elements.mapNotNull { elementAny ->
            val element = elementAny ?: return@mapNotNull null
            listOf("path", "directory", "apk", "dexFile").firstNotNullOfOrNull { field ->
                runCatching {
                    val f = element.javaClass.getDeclaredField(field).apply { isAccessible = true }
                    when (val value: Any? = f.get(element)) {
                        is java.io.File -> if (value.name.endsWith(".apk")) value.absolutePath else null
                        is String -> if (value.endsWith(".apk")) value else null
                        else -> null
                    }
                }.getOrNull()
            }
        }.distinct().also {
            ModernXposedRuntime.log("module apk paths: ${it.joinToString()}")
        }
    }

    /**
     * 兼容旧调用方签名：独立模块版在此接收模块 APK/native 路径；插件形态下
     * native 库由插件目录自动解析，此方法仅保留时序语义。
     */
    fun initializeModulePaths(nativeLibDir: String?, apkPaths: List<String>) = Unit
}
