package dev.amenhancer.ultrawide.hook

/**
 * Target-specific seam for landscape dual-pane / ultrawide layout and player recovery.
 */
data class TargetAdaptation(
    val identity: String,
    val build: TargetBuild = TargetBuild.UNKNOWN,
    val dualPane: DualPaneTarget,
    val playerRecovery: PlayerRecoveryTarget = PlayerRecoveryTarget {
        TargetCapabilityInstall.Unsupported("Native player recovery is not available for this host")
    },
)

fun interface DualPaneTarget {
    fun install(): TargetCapabilityInstall
}

fun interface PlayerRecoveryTarget {
    fun install(): TargetCapabilityInstall
}

sealed class TargetCapabilityInstall(val message: String) {
    class Active(message: String) : TargetCapabilityInstall(message)
    class Unsupported(message: String) : TargetCapabilityInstall(message)
    class Degraded(message: String) : TargetCapabilityInstall(message)
}

internal fun TargetCapabilityInstall.toFeatureInstallResult(): FeatureInstallResult = when (this) {
    is TargetCapabilityInstall.Active -> FeatureInstallResult.active(message)
    is TargetCapabilityInstall.Degraded -> FeatureInstallResult.degraded(message)
    is TargetCapabilityInstall.Unsupported -> FeatureInstallResult.unsupported(message)
}
