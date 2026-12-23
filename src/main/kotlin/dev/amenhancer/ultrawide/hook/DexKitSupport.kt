package dev.amenhancer.ultrawide.hook

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import dev.amenhancer.plugin.api.PluginContext
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.util.zip.ZipFile

/**
 * 插件形态的 DexKit 加载。
 *
 * 关键难点：插件 code.jar 以父优先（parent-first）方式挂在上游 AM++ 模块类加载器下，
 * 因此 `org.luckypray.dexkit.DexKitBridge` 实际由**模块类加载器**加载。JNI 原生方法只
 * 绑定到调用 `System.load` 的类所属类加载器，所以必须让 `System.load` 在模块类加载器的
 * 代码里执行——复用上游 AM++ 的 `AppleMusicDexKitResolver.ensureDexKitLoaded()`。
 *
 * 模块 APK 路径/native 目录从 XposedModule.getModuleApplicationInfo() 获取（上游
 * HookEntry 也是这么做的），不经过 PackageManager，避免 Android 11+ 包可见性拦截；
 * 另保留上游 `AppleMusicHostProfiles.apkPaths`、ProtectionDomain 与 pathList 反射兜底。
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
            // 首选：借上游 AM++ 模块自己的加载管线。System.load 发生在模块类加载器的
            // 代码内，JNI 原生方法随之绑定到模块加载的 DexKitBridge 类。
            runCatching { loadViaModuleRuntime() }
                .onSuccess {
                    loaded = true
                    ModernXposedRuntime.log("libdexkit loaded via AM++ module runtime")
                }
                .onFailure { failures += "module runtime: ${describe(it)}" }

            // 次选：若上游 resolver 不可用，尝试 Runtime.load0(Class, path) 直接指定
            // DexKitBridge 所属类加载器加载从模块 APK 抽出的 libdexkit.so。
            if (!loaded) {
                runCatching { loadDirectIntoModuleClassLoader() }
                    .onSuccess {
                        loaded = true
                        ModernXposedRuntime.log("libdexkit loaded via Runtime.load0(module classloader)")
                    }
                    .onFailure { failures += "runtime.load0: ${describe(it)}" }
            }

            // 兜底：仅当 DexKitBridge 与插件同属一个类加载器时，插件目录直载才有效。
            if (!loaded && DexKitBridge::class.java.classLoader === DexKitSupport::class.java.classLoader) {
                runCatching { System.loadLibrary("dexkit") }
                    .onSuccess { loaded = true }
                    .onFailure { failures += "plugin loadLibrary: ${describe(it)}" }
            }
            check(loaded) { "libdexkit.so unavailable: ${failures.joinToString("; ")}" }
        }
    }

    private fun describe(error: Throwable): String {
        val root = (error as? InvocationTargetException)?.targetException ?: error
        return "${root.javaClass.simpleName}: ${root.message.orEmpty()}"
    }

    /**
     * 反射调用上游 AM++ 的 `AppleMusicDexKitResolver.ensureDexKitLoaded()`：
     * 依次尝试「安装期解包目录 / System.loadLibrary / 从模块 APK 抽取」三条路径。
     */
    private fun loadViaModuleRuntime() {
        val application = pluginContext?.application
            ?: error("plugin context not attached")
        val hostClassLoader = pluginContext?.hostClassLoader
            ?: error("host classloader unavailable")
        val ourCl = DexKitSupport::class.java.classLoader
        val moduleCl = runCatching {
            Class.forName("dev.amenhancer.module.ModuleConstants", false, ourCl).classLoader
        }.getOrNull() ?: DexKitBridge::class.java.classLoader ?: ourCl

        val moduleInfo = resolveModuleApplicationInfo(ourCl)
        val nativeLibraryDir = moduleInfo?.nativeLibraryDir.orEmpty()
        val apkPaths = buildList {
            moduleInfo?.sourceDir?.takeIf { it.isNotBlank() }?.let(::add)
            moduleInfo?.publicSourceDir?.takeIf { it.isNotBlank() }?.let(::add)
            moduleInfo?.splitSourceDirs?.let { addAll(it.filter(String::isNotBlank)) }
            if (isEmpty()) addAll(upstreamApkPaths(ourCl))
            if (isEmpty()) addAll(extractApkPathsFromClassLoader(moduleCl))
            if (isEmpty()) addAll(protectionDomainApk(ourCl))
        }.distinct().filter { File(it).isFile }
        ModernXposedRuntime.log(
            "dexkit module info: nativeDir=$nativeLibraryDir apks=$apkPaths",
        )
        if (apkPaths.isEmpty() && nativeLibraryDir.isBlank()) {
            error("AM++ module APK paths and nativeLibraryDir are both unavailable")
        }

        val resolverClass = Class.forName(
            "io.github.proify.lyricon.amprovider.xposed.AppleMusicDexKitResolver",
            false,
            ourCl,
        )
        ModernXposedRuntime.log("dexkit: resolver class loaded by ${resolverClass.classLoader?.javaClass?.name}")
        val ctor = resolverClass.declaredConstructors
            .firstOrNull { it.parameterTypes.size == 4 }
            ?.apply { isAccessible = true }
            ?: error("AppleMusicDexKitResolver constructor not found")
        val instance = ctor.newInstance(application, hostClassLoader, nativeLibraryDir, apkPaths)
        val ensure = resolverClass.declaredMethods
            .firstOrNull { it.parameterCount == 0 && it.name.startsWith("ensureDexKitLoaded") }
            ?.apply { isAccessible = true }
            ?: error("ensureDexKitLoaded method not found")
        ModernXposedRuntime.log("dexkit: invoking ${ensure.name} on module resolver")
        ensure.invoke(instance)
    }

    /** 通过上游 XposedModule 实例取模块 ApplicationInfo（无需 PackageManager 可见性）。 */
    private fun resolveModuleApplicationInfo(ourCl: ClassLoader): ApplicationInfo? {
        runCatching {
            val runtimeClass = Class.forName(
                "dev.amenhancer.module.hook.ModernXposedRuntime",
                false,
                ourCl,
            )
            val instance = runtimeClass.getField("INSTANCE").get(null)
            val active = runtimeClass.getMethod("activeModule").invoke(instance) ?: return@runCatching null
            val iface = Class.forName("io.github.libxposed.api.XposedInterface", false, ourCl)
            val method = iface.getMethod("getModuleApplicationInfo")
            (method.invoke(active) as? ApplicationInfo)?.also { info ->
                ModernXposedRuntime.log(
                    "dexkit: module info source=${info.sourceDir} native=${info.nativeLibraryDir} splits=${info.splitSourceDirs?.joinToString()}",
                )
            }
        }.onFailure {
            ModernXposedRuntime.log("dexkit: getModuleApplicationInfo failed: ${describe(it)}")
        }.getOrNull()?.let { return it }
        return null
    }

    /** 上游 HookEntry 在 onModuleLoaded 里写入的模块 APK 路径列表。 */
    private fun upstreamApkPaths(ourCl: ClassLoader): List<String> {
        return runCatching {
            val profiles = Class.forName(
                "dev.amenhancer.host.applemusic.AppleMusicHostProfiles",
                false,
                ourCl,
            )
            val field = profiles.getDeclaredField("apkPaths").apply { isAccessible = true }
            (field.get(null) as? List<*>)?.filterIsInstance<String>().orEmpty()
        }.getOrDefault(emptyList())
    }

    /** 从 BaseDexClassLoader.pathList.dexElements 提取模块 APK 路径（最后手段）。 */
    private fun extractApkPathsFromClassLoader(moduleCl: ClassLoader): List<String> {
        return runCatching {
            val pathList = moduleCl.javaClass.getDeclaredField("pathList")
                .apply { isAccessible = true }.get(moduleCl)
                ?: return@runCatching emptyList()
            val elements = pathList.javaClass.getDeclaredField("dexElements")
                .apply { isAccessible = true }.get(pathList) as Array<*>
            elements.mapNotNull { elementAny ->
                val element = elementAny ?: return@mapNotNull null
                listOf("path", "directory", "apk", "dexFile").firstNotNullOfOrNull { field ->
                    runCatching {
                        val f = element.javaClass.getDeclaredField(field).apply { isAccessible = true }
                        when (val value: Any? = f.get(element)) {
                            is File -> if (value.name.endsWith(".apk")) value.absolutePath else null
                            is String -> if (value.endsWith(".apk")) value else null
                            else -> null
                        }
                    }.getOrNull()
                }
            }.distinct()
        }.onFailure {
            ModernXposedRuntime.log("dexkit: pathList extraction failed: ${describe(it)}")
        }.getOrDefault(emptyList())
    }

    private fun protectionDomainApk(ourCl: ClassLoader): List<String> {
        return runCatching {
            val moduleClass = Class.forName("dev.amenhancer.module.ModuleConstants", false, ourCl)
            val location = moduleClass.protectionDomain?.codeSource?.location?.path
            if (!location.isNullOrBlank() && location.endsWith(".apk")) listOf(location) else emptyList()
        }.getOrDefault(emptyList())
    }

    /**
     * 绕过上游 resolver API 的兜底：从模块 APK 抽出 libdexkit.so，再用
     * `Runtime.load0(Class, String)` 显式绑定到 DexKitBridge 所属的模块类加载器。
     */
    private fun loadDirectIntoModuleClassLoader() {
        val application = pluginContext?.application ?: error("plugin context not attached")
        val ourCl = DexKitSupport::class.java.classLoader
        val moduleInfo = resolveModuleApplicationInfo(ourCl)
        val candidates = buildList {
            moduleInfo?.nativeLibraryDir?.takeIf { it.isNotBlank() }?.let {
                add(File(it, "libdexkit.so"))
            }
            moduleInfo?.sourceDir?.let(::add)
            moduleInfo?.publicSourceDir?.let(::add)
            moduleInfo?.splitSourceDirs?.let(::addAll)
            addAll(upstreamApkPaths(ourCl))
            addAll(protectionDomainApk(ourCl))
        }
        val target = File(File(application.codeCacheDir, "dexkit-uw"), "libdexkit.so")
        var libFile: File? = candidates.filterIsInstance<File>().firstOrNull { it.isFile && it.name == "libdexkit.so" }
        if (libFile == null) {
            for (candidate in candidates) {
                if (candidate !is File || !candidate.isFile || !candidate.name.endsWith(".apk")) continue
                val extracted = runCatching {
                    target.parentFile?.mkdirs()
                    ZipFile(candidate).use { zip ->
                        val entry = zip.getEntry("lib/arm64-v8a/libdexkit.so")
                            ?: android.os.Build.SUPPORTED_ABIS.asSequence()
                                .mapNotNull { zip.getEntry("lib/$it/libdexkit.so") }
                                .firstOrNull()
                            ?: return@use false
                        zip.getInputStream(entry).use { input ->
                            target.outputStream().use { output -> input.copyTo(output) }
                        }
                        true
                    }
                }.getOrDefault(false)
                if (extracted) {
                    libFile = target
                    break
                }
            }
        }
        val lib = libFile ?: error("libdexkit.so not found in module APK/native dir")
        val runtime = Runtime.getRuntime()
        val runtimeClass = Runtime::class.java
        val load0 = runCatching {
            runtimeClass.getDeclaredMethod("load0", Class::class.java, String::class.java)
                .apply { isAccessible = true }
        }.getOrElse {
            runtimeClass.getDeclaredMethod("loadLibrary0", Class::class.java, String::class.java)
                .apply { isAccessible = true }
        }
        load0.invoke(runtime, DexKitBridge::class.java, lib.absolutePath)
    }

    /**
     * 兼容旧调用方签名：独立模块版在此接收模块 APK/native 路径；插件形态下
     * native 库由插件目录自动解析，此方法仅保留时序语义。
     */
    fun initializeModulePaths(nativeLibDir: String?, apkPaths: List<String>) = Unit
}
