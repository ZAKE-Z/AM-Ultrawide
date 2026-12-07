package dev.amenhancer.module.hook

import android.content.Context
import android.os.Build
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.util.zip.ZipFile

/**
 * Loads `libdexkit.so` cleanly even when the module APK is installed with
 * `extractNativeLibs=false`, and opens a scoped [DexKitBridge] covering base
 * and split APKs of the host process.
 */
internal object DexKitSupport {
    private const val DEXKIT_LIBRARY_NAME = "libdexkit.so"
    private const val DEXKIT_LIBRARY_SONAME = "dexkit"
    private const val DEXKIT_EXTRACT_DIRECTORY = "dexkit-native"

    @Volatile
    private var nativeLibraryDir: String = ""

    @Volatile
    private var moduleApkPaths: List<String> = emptyList()

    @Volatile
    private var loaded: Boolean = false

    private val loadLock = Any()

    fun initializeModulePaths(nativeLibDir: String?, apkPaths: List<String>) {
        nativeLibraryDir = nativeLibDir.orEmpty()
        moduleApkPaths = apkPaths.distinct()
    }

    fun <T> withBridge(
        context: Context,
        classLoader: ClassLoader,
        block: (DexKitBridge) -> T,
    ): T {
        ensureLoaded(context)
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

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(loadLock) {
            if (loaded) return
            val failures = ArrayList<String>()
            if (loadFromExtractedDir(failures) || loadFromSystemOrApk(context, failures)) {
                loaded = true
                return
            }
            error("DexKit native library unavailable: ${failures.joinToString("; ")}")
        }
    }

    private fun loadFromExtractedDir(failures: MutableList<String>): Boolean {
        if (nativeLibraryDir.isEmpty()) return false
        val file = File(nativeLibraryDir, DEXKIT_LIBRARY_NAME)
        if (!file.isFile) return false
        return runCatching { System.load(file.absolutePath) }
            .onFailure { failures += "extracted load failed: ${it.message}" }
            .isSuccess
    }

    private fun loadFromSystemOrApk(context: Context, failures: MutableList<String>): Boolean {
        if (runCatching { System.loadLibrary(DEXKIT_LIBRARY_SONAME) }
                .onFailure { failures += "System.loadLibrary failed: ${it.message}" }
                .isSuccess
        ) {
            return true
        }
        val extractDir = File(context.codeCacheDir, DEXKIT_EXTRACT_DIRECTORY)
        for (apkPath in moduleApkPaths) {
            val apk = File(apkPath)
            if (!apk.isFile) continue
            for (abi in Build.SUPPORTED_ABIS) {
                val entry = "lib/$abi/$DEXKIT_LIBRARY_NAME"
                val target = File(extractDir, "$abi-$DEXKIT_LIBRARY_NAME")
                val extracted = runCatching {
                    ZipFile(apk).use { zip ->
                        val zipEntry = zip.getEntry(entry) ?: return@use false
                        extractDir.mkdirs()
                        zip.getInputStream(zipEntry).use { input ->
                            target.outputStream().use { output -> input.copyTo(output) }
                        }
                        true
                    }
                }.onFailure { failures += "extract $entry failed: ${it.message}" }.getOrDefault(false)
                if (!extracted) continue
                if (runCatching { System.load(target.absolutePath) }
                        .onFailure { failures += "load $abi failed: ${it.message}" }
                        .isSuccess
                ) {
                    return true
                }
            }
        }
        return false
    }
}
