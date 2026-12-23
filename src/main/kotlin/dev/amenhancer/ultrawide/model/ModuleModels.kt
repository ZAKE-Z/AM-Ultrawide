package dev.amenhancer.ultrawide.model

import dev.amenhancer.ultrawide.ModuleConstants

data class ModuleSettings(
    val dualPaneEnabled: Boolean = true,
    /** Hide status bar while the ultrawide/tablet player is expanded (enabled by default). */
    val dualPaneHideStatusBarEnabled: Boolean = true,
    /** Fixed logical density for Apple Music; 0 follows the system density. */
    val appleMusicDpiOverrideDpi: Int = FOLLOW_SYSTEM_APPLE_MUSIC_DPI,
    val schemaVersion: Int = ModuleConstants.CONFIG_SCHEMA_VERSION,
) {
    companion object {
        const val FOLLOW_SYSTEM_APPLE_MUSIC_DPI = 0
        const val MIN_APPLE_MUSIC_DPI = 160
        const val MAX_APPLE_MUSIC_DPI = 640

        fun isValidAppleMusicDpi(value: Int): Boolean =
            value == FOLLOW_SYSTEM_APPLE_MUSIC_DPI || value in MIN_APPLE_MUSIC_DPI..MAX_APPLE_MUSIC_DPI

        fun normalizeAppleMusicDpi(value: Int): Int =
            value.takeIf(::isValidAppleMusicDpi) ?: FOLLOW_SYSTEM_APPLE_MUSIC_DPI
    }
}

enum class FeatureState {
    ACTIVE,
    DISABLED,
    UNSUPPORTED,
    DEGRADED,
    FAILED,
}

data class FeatureHealth(
    val feature: String,
    val state: FeatureState,
    val message: String,
    val targetVersion: String = "",
)
