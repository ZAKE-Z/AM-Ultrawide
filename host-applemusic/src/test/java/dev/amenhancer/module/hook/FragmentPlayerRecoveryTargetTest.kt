package dev.amenhancer.module.hook

import org.junit.Assert.*
import org.junit.Test

class FragmentPlayerRecoveryTargetTest {
    private val build = TargetBuild("com.apple.android.music", "7.0.99", 1999L)
    private val loader = javaClass.classLoader!!

    @Test fun `missing recovery section reports unsupported without registering hooks`() {
        val target = FragmentPlayerRecoveryTarget(
            application = null,
            classLoader = loader,
            build = build,
            resolveProfile = { PlayerRecoveryFixture.fixtureProfile(includeRecoverySection = false) },
            register = { _, _ -> fail("unexpected repair registration") },
        )
        assertTrue(target.install() is TargetCapabilityInstall.Unsupported)
    }

    @Test fun `missing native member leaves all repair hooks unregistered`() {
        var resolves = 0
        val target = FragmentPlayerRecoveryTarget(
            application = null,
            classLoader = loader,
            build = build,
            resolveProfile = {
                resolves++
                PlayerRecoveryFixture.fixtureProfile(missingField = "player-background-shader")
            },
            register = { _, _ -> fail("partial contract registered") },
        )
        assertTrue(target.install() is TargetCapabilityInstall.Degraded)
        assertSame(target.install(), target.install())
        assertEquals(1, resolves)
    }

    @Test fun `repair callbacks become active only after both layers register once`() {
        var registrations = 0
        var active: HookRegistrationScope? = null
        val target = FragmentPlayerRecoveryTarget(
            application = null,
            classLoader = loader,
            build = build,
            resolveProfile = { PlayerRecoveryFixture.fixtureProfile() },
            register = { _, scope ->
                assertFalse(scope.isActive)
                registrations++
                active = scope
            },
        )
        val result = target.install()
        assertTrue(result is TargetCapabilityInstall.Active)
        assertTrue(checkNotNull(active).isActive)
        assertSame(result, target.install())
        assertEquals(1, registrations)
    }

    @Test fun `partial hook registration closes scope and its listener cleanup`() {
        var cleaned = false
        var captured: HookRegistrationScope? = null
        val target = FragmentPlayerRecoveryTarget(
            application = null,
            classLoader = loader,
            build = build,
            resolveProfile = { PlayerRecoveryFixture.fixtureProfile() },
            register = { _, scope ->
                captured = scope
                scope.onClose { cleaned = true }
                error("fixture registration failure")
            },
        )
        assertTrue(target.install() is TargetCapabilityInstall.Degraded)
        assertTrue(cleaned)
        assertTrue(checkNotNull(captured).isClosed)
        assertFalse(checkNotNull(captured).isActive)
    }
}
