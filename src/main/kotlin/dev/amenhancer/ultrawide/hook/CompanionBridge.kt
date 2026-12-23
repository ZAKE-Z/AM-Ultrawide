package dev.amenhancer.ultrawide.hook

import android.app.Activity
import android.app.Application
import android.net.Uri
import android.os.Bundle
import dev.amenhancer.ultrawide.config.PluginConfigStore
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 独立调节器 App（dev.amenhancer.module）的配置桥。
 *
 * 调节器 App 通过 ContentProvider（`content://dev.amenhancer.module.layout`，
 * method = "readLayout"）对外提供布局/投屏 DPI 参数。本桥在插件内以 600ms 轻量轮询：
 * - 调节器未安装 / 未运行：Provider 不可达，插件继续使用自身配置，功能不受影响；
 * - 调节器有改动：写入插件配置并触发当前 Activity 重排，投屏画面即时生效。
 *
 * 背景：投屏时打开手机上的 Apple Music 会导致车机端退出，因此完整设置页不可用；
 * 用户在调节器 App 中调整（Apple Music 保持后台），参数经此桥实时到达投屏画面。
 */
internal object CompanionBridge {
    private val PROVIDER_URI = Uri.parse("content://dev.amenhancer.module.layout")

    private val INT_KEYS = listOf(
        CarDpiHook.KEY_BROWSE, CarDpiHook.KEY_SONG, CarDpiHook.KEY_GAP, CarDpiHook.KEY_LEFT,
        CarDpiHook.KEY_TITLE_OFFSET, CarDpiHook.KEY_LYRICS_OFFSET_MS,
        CarDpiHook.KEY_CONTROLS_TOP_EDGE, CarDpiHook.KEY_CONTROLS_BOTTOM_EDGE,
        CarDpiHook.KEY_CONTROLS_GAP_PM, CarDpiHook.KEY_CONTROLS_GAP_MM, CarDpiHook.KEY_CONTROLS_GAP_MS,
    )

    @Volatile private var lastSignature: Int = Int.MIN_VALUE
    @Volatile private var currentActivity: WeakReference<Activity>? = null
    @Volatile private var appContext: Application? = null
    private val polling = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor()

    fun start(application: Application) {
        appContext = application
        if (!polling.compareAndSet(false, true)) return
        executor.execute {
            while (polling.get()) {
                runCatching { pollNow() }
                try { Thread.sleep(600) } catch (_: InterruptedException) { return@execute }
            }
        }
    }

    fun stop() {
        polling.set(false)
    }

    fun track(activity: Activity) {
        currentActivity = WeakReference(activity)
    }

    /**
     * 查询调节器最新参数；有变化时写入插件配置并返回 true（调用方负责应用布局）。
     * 写回使用增量提交：DPI 键与布局键一并同步，保证两个设置入口最终一致。
     */
    fun pollNow(): Boolean {
        val context = appContext ?: return false
        val bundle = runCatching {
            context.contentResolver.call(PROVIDER_URI, "readLayout", null, null)
        }.getOrNull() ?: return false
        if (bundle == null || !bundle.containsKey(CarDpiHook.KEY_BROWSE)) return false

        var signature = bundle.getInt(CarDpiHook.KEY_BROWSE)
        for (key in INT_KEYS) signature = signature * 31 + bundle.getInt(key, 0)
        val dpiEnabled = bundle.getInt(CarDpiHook.KEY_CAR_DPI_ENABLED, 1) == 1
        val dpiValue = bundle.getInt(CarDpiHook.KEY_CAR_DPI_VALUE, CarDpiHook.DEFAULT_CAR_DPI)
        signature = signature * 31 + dpiValue + (if (dpiEnabled) 1 else 0)
        if (signature == lastSignature) return false
        lastSignature = signature

        val editor = PluginConfigStore.preferencesOrNull()?.edit() ?: return true
        for (key in INT_KEYS) editor.putInt(key, bundle.getInt(key, 0))
        editor.putBoolean(CarDpiHook.KEY_CAR_DPI_ENABLED, dpiEnabled)
        editor.putInt(CarDpiHook.KEY_CAR_DPI_VALUE, dpiValue)
        editor.apply()
        return true
    }

    /** 轮询到变化后的应用入口：读取插件配置 → 应用布局 → 触发当前 Activity 重排。 */
    fun applyPendingToCurrentActivity() {
        val activity = currentActivity?.get() ?: return
        if (activity.isDestroyed || activity.isFinishing) return
        val prefs = PluginConfigStore.preferencesOrNull() ?: return
        val layout = runCatching { CarDpiHook.readLayout(prefs).normalized() }.getOrNull() ?: return
        activity.runOnUiThread {
            val alive = currentActivity?.get() ?: return@runOnUiThread
            if (alive.isDestroyed || alive.isFinishing) return@runOnUiThread
            TabletArtworkLayoutPolicy.layout = layout
            alive.window?.decorView?.requestLayout()
        }
    }
}
