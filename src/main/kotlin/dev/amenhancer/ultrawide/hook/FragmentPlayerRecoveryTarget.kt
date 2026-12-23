package dev.amenhancer.ultrawide.hook

import android.app.Application
import dev.amenhancer.ultrawide.host.applemusic.AppleMusicHostProfile

/** One dormant registration scope owns both repairs; partial registration cannot affect AM. */
internal class FragmentPlayerRecoveryTarget(
    private val application: Application?,
    private val classLoader: ClassLoader,
    private val build: TargetBuild,
    private val resolveProfile: () -> AppleMusicHostProfile = {
        DynamicAppleMusicResolver.resolveProfile(requireNotNull(application), classLoader, build)
    },
    private val register: (FragmentPlayerRecoveryContract, HookRegistrationScope) -> Unit = { contract, scope ->
        FragmentPlayerArtworkRecovery(contract, scope).install()
        FragmentPlayerBackgroundRecovery(contract, scope).install()
    },
) : PlayerRecoveryTarget {
    private val scope = HookRegistrationScope()
    private var installed: TargetCapabilityInstall? = null

    @Synchronized
    override fun install(): TargetCapabilityInstall {
        installed?.let { return it }
        val result = runCatching {
            val profile = resolveProfile()
            if (profile.document.optJSONObject("playerRecovery") == null) {
                return@runCatching TargetCapabilityInstall.Unsupported("Player recovery symbols unavailable on ${build.displayName}")
            }
            val contract = FragmentPlayerRecoveryContract(classLoader, profile)
            register(contract, scope)
            scope.activate()
            TargetCapabilityInstall.Active("Native static artwork measurement and background lifecycle recovery installed")
        }.getOrElse { error ->
            scope.close()
            runCatching { ModernXposedRuntime.log("Player recovery registration degraded: ${error.message}", error) }
            TargetCapabilityInstall.Degraded("Native player recovery registration failed: ${error.javaClass.simpleName}")
        }
        if (result !is TargetCapabilityInstall.Active) scope.close()
        installed = result
        return result
    }
}
