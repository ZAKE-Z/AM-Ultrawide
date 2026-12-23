package dev.amenhancer.ultrawide.hook

import android.app.Application

/** Installs the Apple Music 7.0+ Fragment dual-pane / ultrawide coordinator using dynamic symbol resolution. */
internal class FragmentDualPaneTarget(
    private val application: Application,
    private val classLoader: ClassLoader,
    private val targetBuild: TargetBuild,
) : DualPaneTarget {
    private val registration = HookRegistrationScope()
    private var installed: TargetCapabilityInstall? = null

    @Synchronized
    override fun install(): TargetCapabilityInstall {
        installed?.let { return it }
        val result = runCatching {
            val profile = DynamicAppleMusicResolver.resolveProfile(application, classLoader, targetBuild)
            FragmentTabletDualPaneCoordinator.install(application, classLoader, profile, registration)
            TargetCapabilityInstall.Active("${targetBuild.displayName} ultrawide/dual-pane active (${profile.id})")
        }.getOrElse { error ->
            registration.close()
            ModernXposedRuntime.log("${targetBuild.displayName} dual-pane registration failed; restoring native player", error)
            TargetCapabilityInstall.Degraded("${targetBuild.displayName} player contract failed: ${error.message}")
        }
        if (result is TargetCapabilityInstall.Active) registration.activate() else registration.close()
        installed = result
        return result
    }
}
