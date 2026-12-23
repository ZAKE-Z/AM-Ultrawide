package dev.amenhancer.ultrawide.config

import android.content.SharedPreferences
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 插件形态的统一配置存储。
 *
 * 独立模块版通过 LSPosed RemotePreferences + ContentProvider 在「模块 App ↔ 宿主」之间
 * 双向同步配置；插件与宿主同进程，全部塌缩为插件数据目录下的单个 JSON 文件，
 * 并以 [asPreferences] 提供 SharedPreferences 兼容视图，保证 CarDpiHook / 设置界面的
 * 读写代码零改动。
 */
object PluginConfigStore {
    private const val CONFIG_FILE_NAME = "ultrawide-config.json"
    private const val SAVE_RETRY_DELAY_MS = 120L

    private val values = ConcurrentHashMap<String, Any>()
    @Volatile private var configFile: File? = null
    private val saveLock = Any()

    /** 供设置界面使用的 SharedPreferences 兼容视图。 */
    @Volatile
    private var preferencesView: SharedPreferences? = null

    fun initialize(dataDirectory: File): SharedPreferences {
        val file = File(dataDirectory, CONFIG_FILE_NAME)
        configFile = file
        runCatching {
            if (file.isFile) {
                val json = JSONObject(file.readText())
                for (key in json.keys()) {
                    when (val value = json.get(key)) {
                        is Boolean -> values[key] = value
                        is Int -> values[key] = value
                        is Long -> values[key] = value.toInt()
                        is Double -> values[key] = value.toInt()
                        is String -> values[key] = value
                    }
                }
            }
        }.onFailure {
            dev.amenhancer.ultrawide.hook.ModernXposedRuntime.log("config load failed; starting fresh", it)
        }
        val view = preferencesView ?: ConfigPreferences().also { preferencesView = it }
        return view
    }

    fun values(): Map<String, Any> = values.toMap()

    /** 已初始化时返回 SharedPreferences 兼容视图，否则返回 null。 */
    fun preferencesOrNull(): SharedPreferences? = preferencesView

    /** 供设置界面使用：未初始化时抛错。 */
    fun preferences(): SharedPreferences =
        preferencesView ?: error("PluginConfigStore.initialize must run before settings UI")

    fun putString(key: String, value: String?) = mutate { if (value == null) it.remove(key) else it[key] = value }
    fun putInt(key: String, value: Int) = mutate { it[key] = value }
    fun putBoolean(key: String, value: Boolean) = mutate { it[key] = value }
    fun remove(key: String) = mutate { it.remove(key) }

    fun contains(key: String): Boolean = values.containsKey(key)

    fun getString(key: String, def: String?): String? = values[key] as? String ?: def
    fun getInt(key: String, def: Int): Int = (values[key] as? Number)?.toInt() ?: def
    fun getBoolean(key: String, def: Boolean): Boolean = values[key] as? Boolean ?: def

    private fun mutate(action: (ConcurrentHashMap<String, Any>) -> Unit) {
        action(values)
        persistAsync()
    }

    private fun persistAsync() {
        Thread {
            persistNow()
        }.start()
    }

    private fun persistNow() {
        val file = configFile ?: return
        synchronized(saveLock) {
            runCatching {
                file.parentFile?.mkdirs()
                val json = JSONObject()
                for ((key, value) in values.toMap()) json.put(key, value)
                val tmp = File(file.parentFile, "$CONFIG_FILE_NAME.tmp")
                tmp.writeText(json.toString())
                if (!tmp.renameTo(file)) {
                    file.writeText(json.toString())
                    tmp.delete()
                }
            }
        }
    }

    /** SharedPreferences 兼容视图：覆盖 CarDpiHook / 设置界面实际用到的读写子集。 */
    private class ConfigPreferences : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = values.toMutableMap()

        override fun getString(key: String, defValues: String?): String? =
            PluginConfigStore.getString(key, defValues)

        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int = PluginConfigStore.getInt(key, defValue)
        override fun getLong(key: String, defValue: Long): Long = PluginConfigStore.getInt(key, defValue.toInt()).toLong()
        override fun getFloat(key: String, defValue: Float): Float = PluginConfigStore.getInt(key, defValue.toInt()).toFloat()
        override fun getBoolean(key: String, defValue: Boolean): Boolean = PluginConfigStore.getBoolean(key, defValue)
        override fun contains(key: String): Boolean = PluginConfigStore.contains(key)

        override fun edit(): SharedPreferences.Editor = ConfigEditor()

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class ConfigEditor : SharedPreferences.Editor {
            private val ops = mutableListOf<() -> Unit>()

            override fun putString(key: String, value: String?): SharedPreferences.Editor =
                apply { ops += { PluginConfigStore.putString(key, value) } }

            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = this
            override fun putInt(key: String, value: Int): SharedPreferences.Editor =
                apply { ops += { PluginConfigStore.putInt(key, value) } }

            override fun putLong(key: String, value: Long): SharedPreferences.Editor = this
            override fun putFloat(key: String, value: Float): SharedPreferences.Editor = this
            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor =
                apply { ops += { PluginConfigStore.putBoolean(key, value) } }

            override fun remove(key: String): SharedPreferences.Editor =
                apply { ops += { PluginConfigStore.remove(key) } }

            override fun clear(): SharedPreferences.Editor = this

            override fun commit(): Boolean {
                ops.forEach { it() }
                ops.clear()
                persistNow()
                return true
            }

            override fun apply() {
                ops.forEach { it() }
                ops.clear()
                persistAsync()
            }
        }
    }
}
