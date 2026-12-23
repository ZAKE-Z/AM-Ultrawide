package dev.amenhancer.ultrawide.host.applemusic

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/** Fast-path bundled 7.0.x profiles and packaged tablet media assets. */
object AppleMusicHostProfiles {
    @Volatile
    private var apkPaths: List<String> = emptyList()

    fun initializeModulePaths(paths: List<String>) {
        apkPaths = paths.distinct()
    }

    private val filenames: List<String> by lazy {
        val index = read("index.json")
        check(index.getInt("schemaVersion") == 1)
        index.getJSONArray("profiles").strings().also { require(it.distinct().size == it.size) }
    }

    private val loaded = ConcurrentHashMap<String, AppleMusicHostProfile>()

    private fun load(name: String): AppleMusicHostProfile = loaded.computeIfAbsent(name) {
        AppleMusicHostProfile(read(name)).also { profile ->
            require(name == "${profile.versionName}-${profile.versionCode}.json")
        }
    }

    val all: List<AppleMusicHostProfile> by lazy {
        filenames.map(::load)
    }

    /** Fast-path lookup for bundled verified 7.0.x builds; unknown versions fall through to dynamic discovery. */
    fun find(packageName: String, versionName: String, versionCode: Long): AppleMusicHostProfile? {
        if (packageName.isBlank()) return null
        val name = "$versionName-$versionCode.json"
        if (name !in filenames) return null
        return load(name)
    }

    internal fun openTabletMediaAsset(name: String): java.io.InputStream {
        val path = "tablet-media/$name"
        AppleMusicHostProfiles::class.java.classLoader?.getResourceAsStream(path)?.let { return it }
        // 插件形态：资源打包在插件 ZIP 的 assets/ 下。
        runCatching {
            dev.amenhancer.ultrawide.UltrawidePlugin.entryContext()?.openAsset(path)
        }.getOrNull()?.let { return it }
        apkPaths.forEach { apk ->
            val bytes = ZipFile(apk).use { zip ->
                zip.getEntry(path)?.let { entry ->
                    zip.getInputStream(entry).use { it.readBytes() }
                }
            }
            if (bytes != null) return bytes.inputStream()
        }
        error("Packaged tablet media asset is unavailable: $name")
    }

    private fun read(name: String): JSONObject {
        require(Regex("[A-Za-z0-9._-]+\\.json").matches(name))
        val path = "host-profiles/$name"
        val resource = AppleMusicHostProfiles::class.java.classLoader?.getResourceAsStream(path)
        if (resource != null) return resource.bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        // 插件形态兜底：profile JSON 同时打包在插件 ZIP 的 assets/ 下。
        runCatching {
            dev.amenhancer.ultrawide.UltrawidePlugin.entryContext()?.openAsset(path)
        }.getOrNull()?.use { stream ->
            return JSONObject(stream.bufferedReader(Charsets.UTF_8).readText())
        }
        apkPaths.forEach { apk ->
            val bytes = runCatching {
                ZipFile(apk).use { zip ->
                    zip.getEntry(path)?.let { entry ->
                        zip.getInputStream(entry).use { it.readBytes() }
                    }
                }
            }.getOrNull()
            if (bytes != null) return JSONObject(bytes.toString(Charsets.UTF_8))
        }
        error("Packaged Apple Music profile is unavailable: $path")
    }
}

class AppleMusicHostProfile internal constructor(val document: JSONObject) {
    init {
        require(document.getInt("schemaVersion") == 1)
    }

    val id: String = document.getString("id")
    val packageName: String = document.getString("packageName")
    val versionName: String = document.getString("versionName")
    val versionCode: Long = document.getLong("versionCode")
    val productionEnabled: Boolean = document.getBoolean("productionEnabled")
    val family: String = document.getString("family")
}

fun JSONArray.strings(): List<String> = List(length()) { getString(it) }
