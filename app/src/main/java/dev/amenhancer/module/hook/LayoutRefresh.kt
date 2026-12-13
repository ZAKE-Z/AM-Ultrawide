package dev.amenhancer.module.hook

import android.app.Activity
import android.app.Application
import android.net.Uri
import android.os.Bundle
import dev.amenhancer.module.BuildConfig
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

internal object LayoutRefresh : Application.ActivityLifecycleCallbacks {
    private val worker = Executors.newSingleThreadExecutor()
    private val uri = Uri.parse("content://${BuildConfig.APPLICATION_ID}.layout")

    override fun onActivityResumed(activity: Activity) {
        val target = WeakReference(activity)
        val resolver = activity.applicationContext.contentResolver
        worker.execute {
            val result = runCatching { resolver.call(uri, "readLayout", null, null) }
                .onFailure { ModernXposedRuntime.log("Layout provider unavailable; using framework settings", it) }
                .getOrNull() ?: return@execute
            val layout = WideLayout(
                result.getInt(CarDpiHook.KEY_BROWSE), result.getInt(CarDpiHook.KEY_SONG, 58),
                result.getInt(CarDpiHook.KEY_GAP, 2), result.getInt(CarDpiHook.KEY_LEFT, 3),
            ).normalized()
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
