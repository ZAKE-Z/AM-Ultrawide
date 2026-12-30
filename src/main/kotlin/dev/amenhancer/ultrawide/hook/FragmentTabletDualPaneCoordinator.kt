package dev.amenhancer.ultrawide.hook

import android.content.Context
import android.view.View
import android.view.ViewGroup
import dev.amenhancer.ultrawide.host.applemusic.AppleMusicHostProfile
import dev.amenhancer.ultrawide.ModuleConstants
import dev.amenhancer.ultrawide.hook.splitscreen.SplitScreenCoordinator
import java.util.WeakHashMap

/** Uses dynamically resolved or fast-path Fragment contracts for Apple Music 7.0+. */
internal object FragmentTabletDualPaneCoordinator {
    private val sessions = WeakHashMap<Any, FragmentTabletDualPaneSession>()
    private val roots = WeakHashMap<Any, ViewGroup>()
    private val failed = WeakHashMap<Any, Boolean>()

    private val progressValues = WeakHashMap<Any, Float>()
    private val lastEligibility = WeakHashMap<Any, String>()
    fun progress(owner: Any): Float? = progressValues[owner]

    fun eligible(context: Context, widthPx: Int = 0, heightPx: Int = 0): Boolean {
        val c = context.resources.configuration
        if (!dev.amenhancer.ultrawide.config.TargetConfigClient.currentSettings().dualPaneEnabled) return false
        // Car projection displays (Car+ / Carlink) and ultrawide windows (width >= 2 x height)
        // are supported explicitly, even when a DPI override or phone-style resource
        // configuration pushes screenWidthDp / useNavigationDrawer below w600dp.
        if (TabletModeQualifier.isWideLayoutTarget(context) ||
            TabletModeQualifier.isUltrawideShape(widthPx, heightPx)) return true
        val drawer = context.resources.getIdentifier("useNavigationDrawer", "bool", ModuleConstants.TARGET_PACKAGE)
        return c.screenWidthDp >= 600 && c.screenWidthDp > c.screenHeightDp && drawer != 0 && context.resources.getBoolean(drawer)
    }

    fun eligible(root: View): Boolean = eligible(root.context, root.width, root.height)

    /** True only when a native three-column session is actually installed for this Activity/display. */
    fun hasInstalledSession(context: Context): Boolean {
        val activity = TabletModeQualifier.activityOf(context)
        val displayId = TabletModeQualifier.displayId(context)
        return synchronized(sessions) {
            sessions.values.any { session ->
                session.installed && failed[session.controller] != true &&
                    if (activity != null) {
                        TabletModeQualifier.activityOf(session.root.context) === activity
                    } else {
                        TabletModeQualifier.displayId(session.root.context) == displayId
                    }
            }
        }
    }

    private fun eligibilitySummary(context: Context, root: View): String {
        val c = context.resources.configuration
        val m = context.resources.displayMetrics
        val drawer = context.resources.getIdentifier("useNavigationDrawer", "bool", ModuleConstants.TARGET_PACKAGE)
        val drawerValue = if (drawer == 0) null else runCatching { context.resources.getBoolean(drawer) }.getOrNull()
        return "eligible=${eligible(context, root.width, root.height)} px=${m.widthPixels}x${m.heightPixels} " +
            "dp=${c.screenWidthDp}x${c.screenHeightDp} density=${c.densityDpi} " +
            "projection=${TabletModeQualifier.isProjectionDisplay(root)} wide=${TabletModeQualifier.isWideLandscape(context)} " +
            "drawer=$drawerValue root=${root.width}x${root.height}"
    }
    fun install(context: Context, loader: ClassLoader, profile: AppleMusicHostProfile, registration: HookRegistrationScope) {
        this.registration = registration
        registration.onClose { sessions.values.toList().forEach { it.destroy() }; sessions.clear(); roots.clear(); failed.clear(); progressValues.clear() }
        val bindings = FragmentDualPanePreflight.resolve(loader, profile)
        ConstraintLayoutPane.warmUp(context, loader)
        val native = bindings.main
        contract = native
        videoContract = bindings.video
        songLayoutRuntime = native.songLayout?.let(::FragmentTabletSongLayoutRuntime)
        SplitScreenCoordinator.install(context, loader, registration, native.behaviorState)
        val lyricsClass = native.lyrics
        val visual = BetaLyricsPaneRuntime(lyricsClass, bindings.karaoke, bindings.lyrics)
        visual.validate()
        lyricsRuntime = visual
        songLayoutRuntime?.install(registration)
        FragmentTabletVideoHandoff(bindings.video).install(registration)
        visual.install(registration)
        installProgressObserver(native)
        hook(native.executeBinding, object : ModernMethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.throwable != null) return
                val view = native.bindingRoot.get(param.thisObject) as? View ?: return
                sessions.values.toList().filter { failed[it.controller] != true }.forEach { session ->
                    guarded(session.controller) { session.onNativeBinding(view) }
                }
            }
        })
        hook(native.paneViewCreated, object : ModernMethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.throwable != null) return
                val view = param.args.firstOrNull() as? View ?: return
                val owner = param.thisObject?.let { native.parent.invoke(it) } ?: return
                sessions[owner]?.takeIf { eligible(view.context, view.width, view.height) }?.prepareComponents(view, param.thisObject)
            }
        })
        hook(native.initialize, object : ModernMethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val owner = param.thisObject ?: return
                val context = native.context.invoke(owner) as? Context ?: return
                if (eligible(context)) native.pane.set(owner, native.states.getValue("SONG"))
            }
            override fun afterHookedMethod(param: MethodHookParam) {
                val owner = param.thisObject ?: return
                roots[owner]?.post { reconcile(owner) }
            }
        })
        hook(native.createView, object : ModernMethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val owner = param.thisObject ?: return
                val root = param.result as? ViewGroup ?: return
                roots[owner] = root
                // Saved right-pane fragments must find the same container before view restoration.
                if (eligible(root) || param.args.getOrNull(2) != null) guarded(owner) {
                    sessions.getOrPut(owner) { FragmentTabletDualPaneSession(owner, root, native, songLayoutRuntime, videoContract) }.prepare()
                }
                root.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
                    if (r - l != oldR - oldL || b - t != oldB - oldT) root.post { reconcile(owner) }
                }
                root.post { reconcile(owner) }
            }
        })
        hook(native.selectPane, object : ModernMethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val owner = param.thisObject ?: return
                val session = sessions[owner] ?: return
                if (!session.installed || !eligible(session.root)) return
                val requested = (param.args[0] as? Enum<*>)?.name ?: return
                // Only lyrics are fixed on the right for the three-column layout. In the
                // switcher variant the playlist also lives there, so QUEUE is routed to the
                // right pane instead of replacing the song column.
                val dedicatedLyrics = FragmentTabletArtworkPolicy.keepsDedicatedLyrics(requested)
                val switcherQueue = DualPaneLayoutVariant.switcher && requested == "QUEUE"
                if (!dedicatedLyrics && !switcherQueue) return
                param.result = null
                guarded(owner) { session.onPaneSelection(requested) }
            }
        })
        hook(native.resume, object : ModernMethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) { param.thisObject?.let { owner -> roots[owner]?.post { reconcile(owner) } } }
        })
        hook(native.destroyView, object : ModernMethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val owner = param.thisObject ?: return
                sessions.remove(owner)?.destroy()
                roots.remove(owner)
                failed.remove(owner)
                progressValues.remove(owner)
            }
        })
    }

    private lateinit var registration: HookRegistrationScope
    private lateinit var contract: FragmentDualPaneContract
    private lateinit var videoContract: FragmentTabletVideoContract
    private var songLayoutRuntime: FragmentTabletSongLayoutRuntime? = null
    private var lyricsRuntime: BetaLyricsPaneRuntime? = null
    private fun hook(method: java.lang.reflect.Method, callback: ModernMethodHook) {
        check(ModernXposedRuntime.hookMethod(method, callback, registration)) { "Reference dual-pane hook failed: $method" }
    }

    /** Let native animation compute its frame, then compose the centered cover offset. */
    private fun installProgressObserver(native: FragmentDualPaneContract) {
        val artwork = native.coverFrame
        val owner = native.callbackOwner
        hook(artwork, object : ModernMethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val controller = owner.get(param.thisObject) ?: return
                sessions[controller]?.takeIf { failed[controller] != true }?.let { session ->
                    guarded(controller) { session.prepareNativeCoverFrame() }
                }
            }
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.throwable != null) return
                val controller = owner.get(param.thisObject) ?: return
                val progress = (param.args[0] as? Number)?.toFloat() ?: return
                if (!progress.isFinite()) return
                progressValues[controller] = progress.coerceIn(0f, 1f)
                sessions[controller]?.takeIf { failed[controller] != true }?.let { session ->
                    guarded(controller) { session.onSlide(progress) }
                }
            }
        })
    }

    /** Catch up when PlayerMainFragment.onCreateView fired before these hooks were installed. */
    fun attachExisting(owner: Any, root: ViewGroup) {
        if (!this::contract.isInitialized) return
        if (!contract.controller.isInstance(owner)) return
        if (roots[owner] === root) return
        roots[owner] = root
        root.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) root.post { reconcile(owner) }
        }
        root.post { reconcile(owner) }
    }

    fun attachExistingLyrics(fragment: Any) {
        lyricsRuntime?.attachExisting(fragment)
    }

    private fun guarded(owner: Any, block: () -> Unit) {
        runCatching(block).onFailure { error -> fail(owner, error) }
    }

    fun fail(owner: Any, error: Throwable) {
        if (failed.put(owner, true) == true) return
        ModernXposedRuntime.log("7.0 tablet dual pane failed; restoring native player", error)
        roots[owner]?.post { runCatching { sessions[owner]?.restore() } }
    }

    private fun reconcile(owner: Any) {
        val root = roots[owner] ?: return
        if (!root.isAttachedToWindow) return
        val summary = eligibilitySummary(root.context, root)
        if (lastEligibility.put(owner, summary) != summary) {
            ModernXposedRuntime.log("dual-pane reconcile: $summary")
        }
        guarded(owner) {
            if (!eligible(root) || failed[owner] == true) {
                sessions[owner]?.restore()
            } else {
                val session = sessions.getOrPut(owner) { FragmentTabletDualPaneSession(owner, root, contract, songLayoutRuntime, videoContract) }
                session.install()
            }
        }
    }

    fun refreshSettings() {
        failed.clear()
        roots.keys.toList().forEach { owner -> roots[owner]?.post { reconcile(owner) } }
    }

    fun onSlide(sheet: View, progress: Float) {
        sessions.values.toList().filter { it.root.parent === sheet && failed[it.controller] != true }.forEach { session -> guarded(session.controller) { session.onSlide(progress) } }
    }

    fun onRestored(owner: Any) { roots[owner]?.post { reconcile(owner) } }
    /** Native video size builders must read the current dual-pane base before sizing children. */
    fun prepareNativeArtworkSize(fragment: Any): android.util.Size? {
        if (!videoContract.song.isInstance(fragment)) return null
        val owner = videoContract.getParent.invoke(fragment) ?: return null
        val session = sessions[owner]?.takeIf {
            it.installed && failed[owner] != true && eligible(it.root.context)
        } ?: return null
        var size: android.util.Size? = null
        guarded(owner) { size = session.prepareNativeArtworkSize(fragment) }
        return size
    }

    /** Recovery and native sizing share the owned slot, even before its new params remeasure. */
    fun artworkSize(cover: View): android.util.Size? = sessions.values.firstNotNullOfOrNull { session ->
        if (failed[session.controller] != true && eligible(session.root)) session.artworkSize(cover) else null
    }
    fun active(player: View?): Boolean = sessions.values.any { it.installed && it.player === player && failed[it.controller] != true && eligible(it.root) }
    fun activeController(owner: Any): Boolean = sessions[owner]?.let {
        it.installed && failed[owner] != true && eligible(it.root)
    } == true
    fun coverReady(player: View?): Boolean = sessions.values.any { it.installed && it.player === player && failed[it.controller] != true && eligible(it.root) && it.nativeCoverReady() }
}
