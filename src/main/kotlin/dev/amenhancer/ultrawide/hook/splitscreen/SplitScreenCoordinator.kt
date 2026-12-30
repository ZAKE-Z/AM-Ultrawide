package dev.amenhancer.ultrawide.hook.splitscreen

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.amenhancer.ultrawide.ModuleConstants
import dev.amenhancer.ultrawide.hook.HookRegistrationScope
import dev.amenhancer.ultrawide.hook.ModernMethodHook
import dev.amenhancer.ultrawide.hook.ModernXposedRuntime
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap

/**
 * Installs the unified landscape/ultrawide split-screen main screen hooks inside Apple Music 7.0+:
 * - Hooks `MusicContentFragment.onViewCreated` / `onDestroyView` to attach [SplitScreenSession].
 * - Locks `BottomSheetBehavior` at `STATE_EXPANDED` while managed in landscape/ultrawide.
 * - Guards left browsing UI against hide/fade and suppresses opaque scrims.
 * - Intercepts Back press while in fullscreen mode to slide back down to split-screen.
 */
internal object SplitScreenCoordinator {
    private const val CONTENT_FRAGMENT_CLASS = "com.apple.android.music.common.fragment.MusicContentFragment"
    private const val PLAYER_SHEET_ID_NAME = "player_sheet_container"

    private val sessionsLock = Any()
    private val sessions = WeakHashMap<Any, SplitScreenSession>()
    private var contentFragmentClass: Class<*>? = null
    private var bottomSheetBridge: BottomSheetBridge? = null

    @Volatile
    private var activeSessions: Array<SplitScreenSession> = emptyArray()

    fun install(
        context: Context,
        loader: ClassLoader,
        registration: HookRegistrationScope,
        knownBehaviorStateField: Field? = null,
    ) {
        val contentFragmentClass = runCatching { loader.loadClass(CONTENT_FRAGMENT_CLASS) }.getOrNull() ?: return
        val bridge = BottomSheetBridge.resolve(context, loader, knownBehaviorStateField) ?: return
        this.contentFragmentClass = contentFragmentClass
        this.bottomSheetBridge = bridge

        registration.onClose {
            val existing = synchronized(sessionsLock) {
                val list = sessions.values.toList()
                sessions.clear()
                activeSessions = emptyArray()
                list
            }
            existing.forEach { runCatching { it.close() } }
            UltrawideSplitModeState.clearAll()
        }

        bridge.installLocks(
            scope = registration,
            isLockedBehavior = { behavior, candidateSheet ->
                val current = activeSessions
                for (i in current.indices) {
                    if (current[i].ownsBehavior(behavior, candidateSheet)) return@installLocks true
                }
                false
            },
            onCollapseRequested = { behavior, candidateSheet ->
                val current = activeSessions
                for (i in current.indices) {
                    if (current[i].ownsBehavior(behavior, candidateSheet)) {
                        current[i].onHostCollapseRequested(behavior)
                        break
                    }
                }
            },
        )

        // Guard left browsing views against sheet-expansion hiding/fading; suppress scrim overlays.
        runCatching {
            val setVisibility = View::class.java.getDeclaredMethod("setVisibility", Integer.TYPE)
            ModernXposedRuntime.hookMethod(setVisibility, object : ModernMethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    val requested = param.args.getOrNull(0) as? Int ?: return
                    if (requested != View.VISIBLE && isGuardedLeftView(view)) {
                        param.args[0] = View.VISIBLE
                    } else if (requested == View.VISIBLE && isSuppressedScrimView(view)) {
                        param.args[0] = View.GONE
                    }
                }
            }, registration)

            val setAlpha = View::class.java.getDeclaredMethod("setAlpha", java.lang.Float.TYPE)
            ModernXposedRuntime.hookMethod(setAlpha, object : ModernMethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val view = param.thisObject as? View ?: return
                    val requested = param.args.getOrNull(0) as? Float ?: return
                    if (requested < 0.99f && isGuardedLeftView(view)) {
                        param.args[0] = 1f
                    } else if (requested > 0f && isSuppressedScrimView(view)) {
                        param.args[0] = 0f
                    }
                }
            }, registration)
        }.onFailure { ModernXposedRuntime.log("Failed to install split-screen left visibility guards", it) }

        // Intercept Back press (all Android versions + Carlink global back key + predictive back)
        // and interactive fullscreen swipe-down gesture while fullscreen player is active.
        runCatching {
            val dispatchKeyEvent = findMethodInHierarchy(Activity::class.java, "dispatchKeyEvent", KeyEvent::class.java)
            if (dispatchKeyEvent != null) {
                ModernXposedRuntime.hookMethod(dispatchKeyEvent, object : ModernMethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!UltrawideSplitModeState.hasActiveFullscreen()) return
                        val event = param.args.getOrNull(0) as? KeyEvent ?: return
                        if (event.keyCode != KeyEvent.KEYCODE_BACK) return
                        when (event.action) {
                            KeyEvent.ACTION_DOWN -> {
                                if (event.repeatCount == 0) {
                                    event.startTracking()
                                }
                                param.result = true
                            }
                            KeyEvent.ACTION_UP -> {
                                if (!event.isCanceled) {
                                    UltrawideSplitModeState.handleBackPressed()
                                }
                                param.result = true
                            }
                        }
                    }
                }, registration)
            }
            val dispatchTouchEvent = findMethodInHierarchy(Activity::class.java, "dispatchTouchEvent", MotionEvent::class.java)
            if (dispatchTouchEvent != null) {
                ModernXposedRuntime.hookMethod(dispatchTouchEvent, object : ModernMethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val session = UltrawideSplitModeState.activeFullscreenSession() ?: return
                        val event = param.args.getOrNull(0) as? MotionEvent ?: return
                        if (session.onFullscreenTouchEvent(event)) {
                            param.result = true
                        }
                    }
                }, registration)
            }
            val onBackPressed = findMethodInHierarchy(Activity::class.java, "onBackPressed")
            if (onBackPressed != null) {
                ModernXposedRuntime.hookMethod(onBackPressed, object : ModernMethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (UltrawideSplitModeState.handleBackPressed()) {
                            param.result = null
                        }
                    }
                }, registration)
            }
            val dispatcherClass = runCatching { loader.loadClass("androidx.activity.OnBackPressedDispatcher") }.getOrNull()
            val dispatchMethod = dispatcherClass?.let { findMethodInHierarchy(it, "onBackPressed") }
            if (dispatchMethod != null) {
                ModernXposedRuntime.hookMethod(dispatchMethod, object : ModernMethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (UltrawideSplitModeState.handleBackPressed()) {
                            param.result = null
                        }
                    }
                }, registration)
            }
        }.onFailure { ModernXposedRuntime.log("Split-screen Back/swipe interception optional hook skipped", it) }

        val onViewCreated = findMethodInHierarchy(
            contentFragmentClass,
            "onViewCreated",
            View::class.java,
            Bundle::class.java,
        ) ?: return
        val onDestroyView = findMethodInHierarchy(contentFragmentClass, "onDestroyView")

        ModernXposedRuntime.hookMethod(onViewCreated, object : ModernMethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.throwable != null) return
                val fragment = param.thisObject ?: return
                val rootView = param.args.getOrNull(0) as? ViewGroup ?: return
                if (contentFragmentClass.isInstance(fragment)) {
                    attachSession(fragment, rootView, bridge)
                }
            }
        }, registration)

        if (onDestroyView != null) {
            ModernXposedRuntime.hookMethod(onDestroyView, object : ModernMethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val fragment = param.thisObject ?: return
                    if (contentFragmentClass.isInstance(fragment)) {
                        detachSession(fragment)
                    }
                }
            }, registration)
        }

        ModernXposedRuntime.log("Unified SplitScreenCoordinator active on $CONTENT_FRAGMENT_CLASS")
    }

    private fun isGuardedLeftView(view: View): Boolean {
        val current = activeSessions
        for (i in current.indices) {
            if (current[i].guardsLeftView(view)) return true
        }
        return false
    }

    private fun isSuppressedScrimView(view: View): Boolean {
        val current = activeSessions
        for (i in current.indices) {
            if (current[i].suppressesScrimView(view)) return true
        }
        return false
    }

    private fun refreshActiveSessionsLocked() {
        activeSessions = sessions.values.toTypedArray()
    }

    /** Catch up when MusicContentFragment.onViewCreated fired before these hooks were installed. */
    fun attachExisting(fragment: Any, rootView: View) {
        val cls = contentFragmentClass ?: return
        val bridge = bottomSheetBridge ?: return
        if (rootView !is ViewGroup || !cls.isInstance(fragment)) return
        val exists = synchronized(sessionsLock) { sessions.containsKey(fragment) }
        if (exists) return
        attachSession(fragment, rootView, bridge)
    }

    private fun attachSession(fragment: Any, root: ViewGroup, bridge: BottomSheetBridge): Boolean {
        val sheetId = root.resources.getIdentifier(PLAYER_SHEET_ID_NAME, "id", ModuleConstants.TARGET_PACKAGE)
        if (sheetId == 0) return false
        val sheet = root.findViewById<View>(sheetId) ?: return false
        val coordinator = sheet.parent as? ViewGroup ?: return false

        detachSession(fragment)
        val session = SplitScreenSession(
            root = root,
            sheet = sheet,
            coordinator = coordinator,
            bridge = bridge,
        )
        synchronized(sessionsLock) {
            sessions[fragment] = session
            refreshActiveSessionsLocked()
        }
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                v.removeOnAttachStateChangeListener(this)
                detachSessionIfSame(fragment, session)
            }
        })
        return true
    }

    private fun detachSession(fragment: Any) {
        val removed = synchronized(sessionsLock) {
            sessions.remove(fragment).also { refreshActiveSessionsLocked() }
        }
        removed?.close()
    }

    private fun detachSessionIfSame(fragment: Any, expected: SplitScreenSession) {
        val removed = synchronized(sessionsLock) {
            if (sessions[fragment] === expected) {
                sessions.remove(fragment).also { refreshActiveSessionsLocked() }
            } else {
                null
            }
        }
        removed?.close()
    }

    private fun findMethodInHierarchy(
        start: Class<*>,
        name: String,
        vararg params: Class<*>,
    ): Method? {
        var cursor: Class<*>? = start
        while (cursor != null && cursor != Any::class.java) {
            val found = runCatching { cursor.getDeclaredMethod(name, *params).apply { isAccessible = true } }.getOrNull()
            if (found != null) return found
            cursor = cursor.superclass
        }
        return null
    }
}
