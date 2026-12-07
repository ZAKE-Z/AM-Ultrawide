package dev.amenhancer.module.hook

import dev.amenhancer.module.ModuleConstants
import dev.amenhancer.module.config.ConfigurationReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddedBootstrapTest {
    @Test
    fun `an empty package-ready process name is deferred to application verification`() {
        val bootstrap = EmbeddedBootstrap()

        assertTrue(
            bootstrap.prepare(
                packageName = ModuleConstants.TARGET_PACKAGE,
                processName = "",
                isFirstPackage = true,
            ),
        )
    }

    @Test
    fun `only the current host main process first package prepares once`() {
        val bootstrap = EmbeddedBootstrap()
        val packageName = "com.apple.android.music.clone"

        assertFalse(bootstrap.prepare(packageName, "$packageName:service", true))
        assertFalse(bootstrap.prepare("other.package", packageName, true))
        assertFalse(bootstrap.prepare(packageName, packageName, false))
        assertTrue(bootstrap.prepare(packageName, packageName, true))
        assertFalse(bootstrap.prepare(packageName, packageName, true))
    }

    @Test
    fun `prepared bootstrap binds one host reader without exact version gating`() {
        val bootstrap = EmbeddedBootstrap()
        val packageName = "com.apple.android.music.clone"
        val reader = reader(mapOf("apple_music_dpi_override_dpi" to 240))

        assertFalse(bootstrap.bind(reader))
        assertTrue(bootstrap.prepare(packageName, packageName, true))
        assertTrue(bootstrap.bind(reader))
        assertEquals(240, bootstrap.reader.values()["apple_music_dpi_override_dpi"])
        assertFalse(bootstrap.bind(reader(emptyMap())))
    }

    private fun reader(values: Map<String, Any>): ConfigurationReader =
        object : ConfigurationReader {
            override fun values(): Map<String, *> = values
        }
}
