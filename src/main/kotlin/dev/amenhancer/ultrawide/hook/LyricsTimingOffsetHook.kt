package dev.amenhancer.ultrawide.hook

import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Applies a user-configurable millisecond offset (`WideLayout.lyricsOffsetMs`) to Apple Music's
 * native TTML lyrics time processor (`SongInfoTimeProcessorNative.processEvents_`), shifting line,
 * word karaoke, background-vocal, and pronunciation sync uniformly to compensate for Bluetooth or
 * Carlink audio latency.
 *
 * `processEvents_` takes an absolute playback timestamp in ms and returns the absolute TTML
 * timestamp of the next lyric event; the caller (`com.apple.android.music.ttml.f.c`) then computes
 * `delay = returnedNextEventTimeMs - rawCurrentPositionMs`. Therefore we must shift BOTH:
 * - input `currentTimeMs` by `+offsetMs` (clamped `>= 0`)
 * - returned `nextEventTimeMs` by `-offsetMs` (leaving sentinel values `<= 0` or near `Long.MAX_VALUE` intact)
 * so both positive (advance) and negative (delay) offsets schedule the next tick accurately.
 */
object LyricsTimingOffsetHook {
    private const val NATIVE_PROCESSOR_CLASS =
        "com.apple.android.music.ttml.javanative.SongInfoTimeProcessorJavaCpp\$SongInfoTimeProcessorNative"
    private const val WRAPPER_PROCESSOR_CLASS =
        "com.apple.android.music.ttml.SongInfoTimeProcessor"
    private const val SENTINEL_MAX_THRESHOLD = Long.MAX_VALUE - 60_000L

    private val installed = AtomicBoolean(false)
    private val activeCallOffset = ThreadLocal<Int>()

    fun install(classLoader: ClassLoader) {
        if (!installed.compareAndSet(false, true)) return
        val target = findProcessEventsMethod(classLoader, NATIVE_PROCESSOR_CLASS, "processEvents_")
            ?: findProcessEventsMethod(classLoader, WRAPPER_PROCESSOR_CLASS, "processEvents")
        if (target == null) {
            ModernXposedRuntime.log("LyricsTimingOffsetHook: processEvents method not found")
            return
        }
        val hooked = ModernXposedRuntime.hookMethod(target, object : ModernMethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val offsetMs = TabletArtworkLayoutPolicy.layout.lyricsOffsetMs
                if (offsetMs == 0) {
                    activeCallOffset.remove()
                    return
                }
                val rawMs = param.args.getOrNull(1) as? Long ?: run {
                    activeCallOffset.remove()
                    return
                }
                activeCallOffset.set(offsetMs)
                param.args[1] = (rawMs + offsetMs).coerceAtLeast(0L)
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val offsetMs = activeCallOffset.get() ?: return
                activeCallOffset.remove()
                if (offsetMs == 0 || param.throwable != null) return
                val nextEventMs = param.result as? Long ?: return
                // Preserve sentinels (<= 0 or near Long.MAX_VALUE meaning no further events).
                if (nextEventMs <= 0L || nextEventMs >= SENTINEL_MAX_THRESHOLD) return
                param.result = (nextEventMs - offsetMs).coerceAtLeast(1L)
            }
        })
        ModernXposedRuntime.log("LyricsTimingOffsetHook: installed=$hooked target=${target.declaringClass.simpleName}.${target.name}")
    }

    private fun findProcessEventsMethod(classLoader: ClassLoader, className: String, methodName: String): Method? {
        val cls = runCatching { classLoader.loadClass(className) }.getOrNull() ?: return null
        return cls.declaredMethods.firstOrNull { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.name == methodName &&
                m.parameterTypes.size >= 2 &&
                m.parameterTypes[1] == java.lang.Long.TYPE
        }?.apply { isAccessible = true }
    }
}
