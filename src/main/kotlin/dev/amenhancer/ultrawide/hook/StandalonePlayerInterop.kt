package dev.amenhancer.ultrawide.hook

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import dev.amenhancer.ultrawide.ModuleConstants
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Keeps the upstream AM++ standalone Compose player from masking the plugin's native
 * three-column player whenever the ultrawide/dual-pane layout is eligible.
 *
 * Upstream AM++ 1.7.x mounts its own Compose player over the native Fragment player and,
 * when expanded, hides the native coordinator. Its layout only knows Portrait/Narrow/Tablet
 * (two columns), so on an ultrawide/car display it replaces the plugin's three-column native
 * layout with the stock two-column layout. We intercept the upstream session entry points
 * (expand callback, mini drag takeover, and late display/config changes) and decline takeover
 * while the plugin's Fragment dual-pane layout is eligible. Portrait/non-eligible screens keep
 * the upstream standalone player unchanged.
 */
internal object StandalonePlayerInterop {
    private const val SESSION_CLASS = "dev.amenhancer.module.hook.StandalonePlayerSession"
    private const val OWNERSHIP_CLASS_SUFFIX = ".PlayerOwnership"
    private const val TOUCH_CLASS = "android.view.MotionEvent"

    private val releasedLogged = AtomicBoolean(false)
    private val lastOpenDecision = AtomicReference("")

    fun install(hostLoader: ClassLoader) {
        val sessionClass = findSessionClass(hostLoader) ?: run {
            ModernXposedRuntime.log("Standalone player interop skipped: upstream session class not found")
            return
        }
        val rootField = findField(sessionClass) { field ->
            field.name == "root" && ViewGroup::class.java.isAssignableFrom(field.type)
        } ?: findField(sessionClass) { field ->
            ViewGroup::class.java.isAssignableFrom(field.type) && !Modifier.isStatic(field.modifiers)
        }
        val ownershipField = findField(sessionClass) { field ->
            field.name == "ownership" || field.type.name.endsWith(OWNERSHIP_CLASS_SUFFIX)
        }
        val open = sessionClass.declaredMethods.firstOrNull { method ->
            method.name == "open" && method.parameterTypes.size == 1 &&
                method.parameterTypes[0] == Boolean::class.javaPrimitiveType &&
                method.returnType == Boolean::class.javaPrimitiveType
        }
        val touch = sessionClass.declaredMethods.firstOrNull { method ->
            method.name == "observeContentTouch" && method.parameterTypes.size == 1 &&
                method.parameterTypes[0].name == TOUCH_CLASS
        }
        if (open == null || touch == null || rootField == null) {
            ModernXposedRuntime.log(
                "Standalone player interop skipped: upstream session contract not found " +
                    "(open=${open != null}, touch=${touch != null}, root=${rootField != null}, " +
                    "loader=${sessionClass.classLoader?.javaClass?.name})",
            )
            return
        }

        val scope = HookRegistrationScope()
        val openHooked = runCatching {
            ModernXposedRuntime.hookMethod(open, object : ModernMethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val session = param.thisObject ?: return
                    val root = runCatching { rootField.get(session) as? View }.getOrNull()
                    val context = sessionContext(session, rootField, sessionClass) ?: return
                    val width = root?.width ?: 0
                    val height = root?.height ?: 0
                    val description = describe(context) + ", root=${width}x$height"
                    val eligible = runCatching {
                        FragmentTabletDualPaneCoordinator.eligible(context, width, height)
                    }.getOrDefault(false)
                    val wideTarget = TabletModeQualifier.isWideLayoutTarget(context) ||
                        TabletModeQualifier.isUltrawideShape(width, height)
                    val nativeActive = runCatching { FragmentTabletDualPaneCoordinator.hasInstalledSession(context) }.getOrDefault(false)
                    if (!shouldDeferToNative(context, root)) {
                        val decision = "keep:$description:eligible=$eligible:wide=$wideTarget:native=$nativeActive"
                        if (lastOpenDecision.getAndSet(decision) != decision) {
                            ModernXposedRuntime.log(
                                "Standalone player kept for layout ($description, eligible=$eligible, " +
                                    "wideTarget=$wideTarget, nativeActive=$nativeActive)",
                            )
                        }
                        return
                    }
                    param.result = false
                    val decision = "defer:$description:eligible=$eligible:wide=$wideTarget:native=$nativeActive"
                    if (lastOpenDecision.getAndSet(decision) != decision) {
                        ModernXposedRuntime.log(
                            "Standalone player deferred to native three-column layout ($description, " +
                                "eligible=$eligible, wideTarget=$wideTarget, nativeActive=$nativeActive)",
                        )
                    }
                }
            }, scope)
        }.getOrElse { error ->
            ModernXposedRuntime.log("Standalone player open hook unavailable", error)
            false
        }

        val touchHooked = runCatching {
            ModernXposedRuntime.hookMethod(touch, object : ModernMethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val session = param.thisObject ?: return
                    val root = runCatching { rootField.get(session) as? View }.getOrNull()
                    val context = sessionContext(session, rootField, sessionClass) ?: return
                    if (!shouldDeferToNative(context, root)) return
                    // Mini-player drag gestures normally bypass open() and take over the
                    // native sheet directly; hand them back to the native Fragment player.
                    param.result = null
                }
            }, scope)
        }.getOrElse { error ->
            ModernXposedRuntime.log("Standalone player touch hook unavailable", error)
            false
        }

        val releaseHook = ownershipField?.let { ownership ->
            sessionClass.declaredMethods.firstOrNull { method ->
                method.name == "refreshOwnedGeometry" && method.parameterTypes.isEmpty()
            }?.let { refresh ->
                runCatching {
                    ModernXposedRuntime.hookMethod(refresh, object : ModernMethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val session = param.thisObject ?: return
                            val root = runCatching { rootField.get(session) as? View }.getOrNull()
                            val context = sessionContext(session, rootField, sessionClass) ?: return
                            if (!shouldDeferToNative(context, root)) return
                            val owner = runCatching { ownership.get(session) }.getOrNull() ?: return
                            if (!isOwned(owner)) return
                            // Rotation or late display attach can leave an already-expanded
                            // Compose player owning the sheet. Release it back to the native
                            // expanded layout; subsequent open/touch attempts stay deferred.
                            runCatching { clearOwnership(owner) }
                                .onSuccess {
                                    if (releasedLogged.compareAndSet(false, true)) {
                                        ModernXposedRuntime.log(
                                            "Standalone player released to native three-column layout (${describe(context)})",
                                        )
                                    }
                                }
                                .onFailure {
                                    ModernXposedRuntime.log("Standalone player release to native layout failed", it)
                                }
                        }
                    }, scope)
                }.getOrElse { error ->
                    ModernXposedRuntime.log("Standalone player ownership hook unavailable", error)
                    false
                } ?: false
            } ?: false
        } ?: false

        if (!openHooked && !touchHooked && !releaseHook) {
            scope.close()
            ModernXposedRuntime.log("Standalone player interop inactive: no hook installed")
            return
        }
        scope.activate()
        ModernXposedRuntime.log(
            "Standalone player interop installed (open=$openHooked, touch=$touchHooked, release=$releaseHook)",
        )
    }

    /**
     * Same eligibility as the native Fragment dual-pane layout; otherwise leave upstream alone.
     * On car/ultrawide projection displays also require the native three-column session to be
     * actually installed, so a failed native layout never leaves Apple Music with no AM++ player.
     */
    private fun shouldDeferToNative(context: Context, root: View?): Boolean = runCatching {
        val width = root?.width ?: 0
        val height = root?.height ?: 0
        if (!FragmentTabletDualPaneCoordinator.eligible(context, width, height)) return@runCatching false
        val wideTarget = TabletModeQualifier.isWideLayoutTarget(context) ||
            TabletModeQualifier.isUltrawideShape(width, height)
        if (!wideTarget) return@runCatching true
        FragmentTabletDualPaneCoordinator.hasInstalledSession(context)
    }.getOrDefault(false)

    private fun isOwned(owner: Any): Boolean = runCatching {
        owner.javaClass.methods.firstOrNull { it.name == "getOwned" && it.parameterCount == 0 }
            ?.invoke(owner) as? Boolean
    }.getOrNull() == true

    private fun clearOwnership(owner: Any) {
        val method = owner.javaClass.methods.firstOrNull { it.name == "clear" && it.parameterCount == 0 }
            ?: owner.javaClass.declaredMethods.firstOrNull { it.name == "clear" && it.parameterCount == 0 }
                ?.apply { isAccessible = true }
            ?: error("PlayerOwnership.clear not found")
        method.invoke(owner)
    }

    private fun sessionContext(session: Any, rootField: Field, sessionClass: Class<*>): Context? {
        val root = runCatching { rootField.get(session) as? View }.getOrNull()
        root?.context?.let { return it }
        val activityField = runCatching {
            sessionClass.getDeclaredField("activity").apply { isAccessible = true }
        }.getOrNull() ?: return null
        return runCatching { activityField.get(session) as? Context }.getOrNull()
    }

    private fun describe(context: Context): String {
        val config = context.resources.configuration
        val drawer = context.resources.getIdentifier("useNavigationDrawer", "bool", ModuleConstants.TARGET_PACKAGE)
        val drawerValue = if (drawer == 0) null else runCatching { context.resources.getBoolean(drawer) }.getOrNull()
        val metrics = context.resources.displayMetrics
        return buildString {
            append(config.screenWidthDp).append('x').append(config.screenHeightDp).append("dp")
            append(", px=").append(metrics.widthPixels).append('x').append(metrics.heightPixels)
            if (config.orientation == Configuration.ORIENTATION_LANDSCAPE) append(" landscape")
            else append(" portrait")
            append(", density=").append(config.densityDpi)
            append(", projection=").append(TabletModeQualifier.isProjectionDisplay(context))
            append(", navigationDrawer=").append(drawerValue)
        }
    }

    private fun findSessionClass(hostLoader: ClassLoader): Class<*>? {
        val loaders = buildList {
            add(StandalonePlayerInterop::class.java.classLoader)
            add(Thread.currentThread().contextClassLoader)
            add(hostLoader)
        }.filterNotNull().distinct()
        for (loader in loaders) {
            runCatching { Class.forName(SESSION_CLASS, false, loader) }.getOrNull()?.let { return it }
        }
        return runCatching { Class.forName(SESSION_CLASS) }.getOrNull()
    }

    private fun findField(type: Class<*>, predicate: (Field) -> Boolean): Field? =
        type.declaredFields.firstOrNull(predicate)?.also { field ->
            runCatching { field.isAccessible = true }
        }
}
