package dev.amenhancer.module.config

import dev.amenhancer.module.model.ModuleSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleSettingsSchemaTest {
    @Test
    fun defaultsEnableDualPaneAndImmersiveStatusBar() {
        val defaults = ModuleSettingsSchema.decode(emptyMap<String, Any>())
        assertTrue(defaults.dualPaneEnabled)
        assertTrue(defaults.dualPaneHideStatusBarEnabled)
        assertEquals(ModuleSettings.FOLLOW_SYSTEM_APPLE_MUSIC_DPI, defaults.appleMusicDpiOverrideDpi)
    }

    @Test
    fun roundTripsExplicitSettingsAndNormalizesDpi() {
        val encoded = ModuleSettingsSchema.encode(
            ModuleSettings(
                dualPaneEnabled = false,
                dualPaneHideStatusBarEnabled = false,
                appleMusicDpiOverrideDpi = 240,
            ),
        )
        val decoded = ModuleSettingsSchema.decode(encoded)
        assertFalse(decoded.dualPaneEnabled)
        assertFalse(decoded.dualPaneHideStatusBarEnabled)
        assertEquals(240, decoded.appleMusicDpiOverrideDpi)

        val invalidDpi = ModuleSettingsSchema.decode(mapOf("apple_music_dpi_override_dpi" to 99))
        assertEquals(ModuleSettings.FOLLOW_SYSTEM_APPLE_MUSIC_DPI, invalidDpi.appleMusicDpiOverrideDpi)
    }
}
