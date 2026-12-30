package dev.amenhancer.ultrawide.hook

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import dev.amenhancer.ultrawide.hook.splitscreen.SplitScreenCoordinator
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Apple Music creates its main content and player fragments immediately while the plugin is
 * still resolving the host profile on the background thread. When resolution is slow (cold
 * cache, update, restart) the initial onViewCreated/onCreateView callbacks fire before our
 * hooks exist, leaving the app without split-screen/native dual-pane until a rotation or
 * fragment recreation. This scanner catches up with already-created fragments after hooks
 * are registered and retries briefly while the initial layout settles.
 */
internal object RetroactiveAttach {
    private val main = Handler(Looper.getMainLooper())
    private val scheduled = AtomicBoolean(false)
    private val retryDelays = longArrayOf(0L, 100L, 250L, 600L, 1200L, 2200L, 4000L, 6500L)

    fun schedule() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { schedule() }
            return
        }
        if (!scheduled.compareAndSet(false, true)) return
        for (delay in retryDelays) {
            main.postDelayed({ runCatching { attachExistingAll() }.onFailure {
                ModernXposedRuntime.log("retroactive attach failed", it)
            } }, delay)
        }
    }

    fun onActivityResumed(activity: Activity) {
        ActivityRegistry.record(activity)
        main.post { runCatching { attachExistingIn(activity) }.onFailure {
            ModernXposedRuntime.log("retroactive attach on resume failed", it)
        } }
    }

    fun attachExistingAll() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { attachExistingAll() }
            return
        }
        ActivityRegistry.all().forEach { activity ->
            runCatching { attachExistingIn(activity) }.onFailure {
                ModernXposedRuntime.log("retroactive attach scan failed", it)
            }
        }
    }

    private fun attachExistingIn(activity: Activity) {
        if (activity.isDestroyed || activity.isFinishing) return
        val fragments = collectFragments(activity)
        if (fragments.isEmpty()) return
        for (fragment in fragments) {
            val view = runCatching {
                fragment.javaClass.methods.firstOrNull { it.name == "getView" && it.parameterCount == 0 }
                    ?.invoke(fragment) as? View
            }.getOrNull()
            if (view is ViewGroup) {
                runCatching { SplitScreenCoordinator.attachExisting(fragment, view) }
                runCatching { FragmentTabletDualPaneCoordinator.attachExisting(fragment, view) }
            }
            runCatching { FragmentTabletDualPaneCoordinator.attachExistingLyrics(fragment) }
        }
    }

    private fun collectFragments(activity: Activity): List<Any> {
        val manager = runCatching {
            activity.javaClass.methods.firstOrNull {
                it.name == "getSupportFragmentManager" && it.parameterCount == 0
            }?.invoke(activity)
        }.getOrNull()
        if (manager != null) {
            val result = ArrayList<Any>()
            collectFromManager(manager, result, 0)
            if (result.isNotEmpty()) return result
        }
        // Framework fragments fallback (older hosts).
        val frameworkManager = runCatching { activity.fragmentManager }.getOrNull()
        if (frameworkManager != null) {
            val result = ArrayList<Any>()
            collectFromManager(frameworkManager, result, 0)
            if (result.isNotEmpty()) return result
        }
        return emptyList()
    }

    private fun collectFromManager(manager: Any, out: MutableList<Any>, depth: Int) {
        if (depth > 8) return
        val fragments = runCatching {
            manager.javaClass.methods.firstOrNull { it.name == "getFragments" && it.parameterCount == 0 }
                ?.invoke(manager) as? List<*>
        }.getOrNull().orEmpty()
        for (fragment in fragments) {
            if (fragment == null) continue
            out.add(fragment)
            val childManager = runCatching {
                fragment.javaClass.methods.firstOrNull {
                    it.name == "getChildFragmentManager" && it.parameterCount == 0
                }?.invoke(fragment)
            }.getOrNull()
            if (childManager != null) collectFromManager(childManager, out, depth + 1)
        }
    }
}
