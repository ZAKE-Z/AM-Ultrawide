package dev.amenhancer.module.hook

import dev.amenhancer.module.model.FeatureState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureInstallResultTest {
    private fun source(relativePath: String): String = sequenceOf(
        File(relativePath),
        File("../$relativePath"),
    ).firstOrNull(File::isFile)?.readText()
        ?: error("$relativePath was not found from the unit-test working directory")

    @Test
    fun `factories preserve distinct install outcomes`() {
        assertEquals(FeatureState.ACTIVE, FeatureInstallResult.active("installed").state)
        assertEquals(FeatureState.DISABLED, FeatureInstallResult.disabled().state)
        assertEquals(FeatureState.UNSUPPORTED, FeatureInstallResult.unsupported("requires 7.0+").state)
        assertEquals(FeatureState.DEGRADED, FeatureInstallResult.degraded("fallback").state)
        assertEquals(FeatureState.FAILED, FeatureInstallResult.failed("boom").state)
    }

    @Test
    fun `install outcomes reject blank diagnostics`() {
        assertThrows(IllegalArgumentException::class.java) {
            FeatureInstallResult.active("   ")
        }
    }

    @Test
    fun `entry delegates both installation phases to the minimal feature module`() {
        val entry = source("app/src/main/java/dev/amenhancer/module/hook/HookEntry.kt")
        val installation = source("app/src/main/java/dev/amenhancer/module/hook/FeatureInstallation.kt")

        assertTrue(entry.contains("FeatureInstallation.installEmbedded("))
        listOf(
            "DualPaneResourceHook.install",
            "LayoutInflationRegistry.install",
            "FeatureHook",
        ).forEach { leaked -> assertFalse("entry leaked $leaked", entry.contains(leaked)) }

        val orderedFeatures = listOf(
            "PlayerRecoveryFeature()",
            "DualPaneFeature()",
            "AppleMusicDpiOverrideFeature()",
        ).map(installation::indexOf)
        assertTrue(orderedFeatures.all { it >= 0 })
        assertEquals(orderedFeatures.sorted(), orderedFeatures)
        assertTrue(installation.contains("AppleMusicHostFactory.registerDualPaneResources()"))
        assertTrue(installation.contains("AppleMusicHostFactory::installLayoutCallbacks"))
    }
}
