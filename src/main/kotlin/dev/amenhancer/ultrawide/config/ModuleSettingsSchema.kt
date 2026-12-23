package dev.amenhancer.ultrawide.config

import dev.amenhancer.ultrawide.ModuleConstants
import dev.amenhancer.ultrawide.model.ModuleSettings

object ModuleSettingsSchema {
    fun decode(values: Map<String, *>): ModuleSettings = ModuleSettings(
        dualPaneEnabled = values.boolean(KEY_DUAL_PANE, default = true),
        dualPaneHideStatusBarEnabled = values.boolean(KEY_DUAL_PANE_HIDE_STATUS_BAR, default = true),
        appleMusicDpiOverrideDpi = ModuleSettings.normalizeAppleMusicDpi(
            values.number(KEY_APPLE_MUSIC_DPI_OVERRIDE_DPI) ?: ModuleSettings.FOLLOW_SYSTEM_APPLE_MUSIC_DPI,
        ),
        schemaVersion = values.number(KEY_SCHEMA_VERSION) ?: ModuleConstants.CONFIG_SCHEMA_VERSION,
    )

    fun decodeOrdinarySettings(values: Map<String, *>): ModuleSettings = decode(values)

    fun encode(settings: ModuleSettings): Map<String, Any> = linkedMapOf(
        KEY_DUAL_PANE to settings.dualPaneEnabled,
        KEY_DUAL_PANE_HIDE_STATUS_BAR to settings.dualPaneHideStatusBarEnabled,
        KEY_APPLE_MUSIC_DPI_OVERRIDE_DPI to ModuleSettings.normalizeAppleMusicDpi(
            settings.appleMusicDpiOverrideDpi,
        ),
        KEY_SCHEMA_VERSION to ModuleConstants.CONFIG_SCHEMA_VERSION,
    )

    private fun Map<String, *>.boolean(key: String, default: Boolean): Boolean =
        this[key] as? Boolean ?: default

    private fun Map<String, *>.number(key: String): Int? = (this[key] as? Number)?.toInt()

    private const val KEY_DUAL_PANE = "dual_pane_enabled"
    private const val KEY_DUAL_PANE_HIDE_STATUS_BAR = "dual_pane_hide_status_bar_enabled"
    private const val KEY_APPLE_MUSIC_DPI_OVERRIDE_DPI = "apple_music_dpi_override_dpi"
    private const val KEY_SCHEMA_VERSION = "schema_version"
}
