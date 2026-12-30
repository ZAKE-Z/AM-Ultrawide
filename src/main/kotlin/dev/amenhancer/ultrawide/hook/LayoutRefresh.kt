package dev.amenhancer.ultrawide.hook

import android.app.Activity
import android.app.Application
import android.os.Bundle
import dev.amenhancer.ultrawide.config.PluginConfigStore
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/**
 * 每次 Activity resume 时，把插件配置存储中的最新布局同步进
 * [TabletArtworkLayoutPolicy] 并触发重排。
 *
 * 独立模块版经由 ContentProvider 跨进程读取模块 App 的配置；插件与宿主同进程，
 * 直接读内存配置即可。
 */
internal object LayoutRefresh : Application.ActivityLifecycleCallbacks {
    private val worker = Executors.newSingleThreadExecutor()

    override fun onActivityResumed(activity: Activity) {
        val target = WeakReference(activity)
        ActivityRegistry.record(activity)
        RetroactiveAttach.onActivityResumed(activity)
        CompanionBridge.track(activity)
        runCatching { CompanionBridge.ensureReceiverRegistered(activity) }
        worker.execute {
            runCatching { CompanionBridge.pollNow() }
            val prefs = PluginConfigStore.preferencesOrNull()
            if (prefs == null) {
                ModernXposedRuntime.log("layout config store not initialized; keeping current")
                return@execute
            }
            val layout = runCatching {
                CarDpiHook.readLayout(prefs).normalized()
            }.getOrElse { error ->
                ModernXposedRuntime.log("layout config unavailable; keeping current", error)
                return@execute
            }
            target.get()?.runOnUiThread {
                val resumed = target.get() ?: return@runOnUiThread
                if (resumed.isDestroyed || resumed.isFinishing) return@runOnUiThread
                TabletArtworkLayoutPolicy.layout = layout
                resumed.window.decorView.requestLayout()
            }
        }
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
