package dev.amenhancer.ultrawide.hook

import android.app.Application

/** Apple Music 7.0+ composition for landscape/ultrawide dual-pane, player recovery, and DPI override. */
object AppleMusicHostFactory {
    fun initializeModulePaths(nativeLibDir: String?, apkPaths: List<String>) {
        dev.amenhancer.ultrawide.host.applemusic.AppleMusicHostProfiles.initializeModulePaths(apkPaths)
        DexKitSupport.initializeModulePaths(nativeLibDir, apkPaths)
    }

    fun isSupportedHost(classLoader: ClassLoader): Boolean =
        DynamicAppleMusicResolver.isSupportedHost(classLoader)

    fun installDensity(application: Application, configuredDpi: Int): AppleMusicDpiOverrideStatus =
        AppleMusicDpiOverrideRuntime.install(application, configuredDpi)

    fun densityStatus(): AppleMusicDpiOverrideStatus = AppleMusicDpiOverrideRuntime.status

    fun registerDualPaneResources() {
        DualPaneResourceHook.install()
        FragmentDualPaneResources.install()
    }

    fun installLayoutCallbacks() = LayoutInflationRegistry.install()

    fun appleMusic(
        application: Application,
        classLoader: ClassLoader,
    ): TargetAdaptation {
        val build = targetBuild(application)
        return TargetAdaptation(
            identity = build.displayName,
            build = build,
            dualPane = FragmentDualPaneTarget(application, classLoader, build),
            playerRecovery = FragmentPlayerRecoveryTarget(application, classLoader, build),
        )
    }
}
