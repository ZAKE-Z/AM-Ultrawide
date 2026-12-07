package dev.amenhancer.module.hook

import dev.amenhancer.host.applemusic.AppleMusicHostProfiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicResolutionContractTest {
    @Test
    fun `bundled fast-path 7_0 profiles stay trimmed to landscape and recovery sections`() {
        val profiles = AppleMusicHostProfiles.all
        assertTrue(profiles.size >= 4)
        for (profile in profiles) {
            assertEquals("fragment-content", profile.family)
            assertTrue(profile.document.has("fragmentDualPane"))
            assertTrue(profile.document.has("fragmentLyricsRuntime"))
            assertTrue(profile.document.has("fragmentKaraokeWidth"))
            assertTrue(profile.document.has("fragmentTabletVideoHandoff"))
            assertTrue(profile.document.has("playerRecovery"))
            // Ensure bloated unrelated upstream sections were pruned
            assertTrue(!profile.document.has("lyricBlur"))
            assertTrue(!profile.document.has("fragmentChrome"))
            assertTrue(!profile.document.has("artistComposeProfile"))
            assertTrue(!profile.document.has("startupPagePrewarm"))
            assertTrue(!profile.document.has("settings"))
        }
    }

    @Test
    fun `constraintField resolves obfuscated ConstraintLayout LayoutParams fields`() {
        val paramsClass = androidx.constraintlayout.widget.ConstraintLayout.b::class.java
        assertNotNull(ConstraintLayoutPane.constraintField(paramsClass, "guideBegin"))
        assertNotNull(ConstraintLayoutPane.constraintField(paramsClass, "startToStart"))
        assertNotNull(ConstraintLayoutPane.constraintField(paramsClass, "bottomToBottom"))
        assertNotNull(ConstraintLayoutPane.constraintField(paramsClass, "matchConstraintPercentHeight"))
    }
}
