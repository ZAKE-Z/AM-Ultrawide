package dev.amenhancer.ultrawide.hook

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Holds the host Activity's onCreate until the plugin's initial hook registration completes.
 *
 * AM++ loads plugins asynchronously on a background thread, while Apple Music starts creating
 * its fragments immediately. Waiting here (bounded) makes the plugin's hooks active before the
 * first fragment views are inflated, instead of relying only on retroactive catch-up.
 */
internal object HookReadyGate {
    private const val MAX_WAIT_MS = 2500L
    private const val SLOW_WAIT_LOG_MS = 120L

    private val ready = CountDownLatch(1)
    private val installed = AtomicBoolean(false)
    private val slowLogged = AtomicBoolean(false)
    private val timeoutLogged = AtomicBoolean(false)

    fun install() {
        if (!installed.compareAndSet(false, true)) return
        runCatching {
            val onCreate = Activity::class.java.getDeclaredMethod("onCreate", Bundle::class.java)
            ModernXposedRuntime.hookMethod(onCreate, object : ModernMethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (ready.count == 0L) return
                    val start = SystemClock.uptimeMillis()
                    val done = ready.await(MAX_WAIT_MS, TimeUnit.MILLISECONDS)
                    val waited = SystemClock.uptimeMillis() - start
                    if (!done) {
                        if (timeoutLogged.compareAndSet(false, true)) {
                            ModernXposedRuntime.log(
                                "HookReadyGate timed out after ${waited}ms; RetroactiveAttach will catch up",
                            )
                        }
                    } else if (waited >= SLOW_WAIT_LOG_MS && slowLogged.compareAndSet(false, true)) {
                        ModernXposedRuntime.log("HookReadyGate released initial Activity after ${waited}ms")
                    }
                }
            })
        }.onFailure { ModernXposedRuntime.log("HookReadyGate install failed open", it) }
    }

    fun release() {
        ready.countDown()
    }
}
