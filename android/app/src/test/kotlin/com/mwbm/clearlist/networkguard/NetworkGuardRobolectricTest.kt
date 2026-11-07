package com.mwbm.clearlist.networkguard

import com.mwbm.clearlist.networkguard.fixtures.ReachesForTheServerFixture
import com.mwbm.clearlist.testing.networkguard.NetworkGuard
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.JUnitCore

/**
 * `:testing:network-guard` in an Android module: `AndroidJUnit4` runs Robolectric through the guard's runner (the
 * convention plugin names it in `android.junit.runner`), so a Robolectric test that tries to reach a real server fails
 * even when the code under test took the refusal for being offline. A plain JUnit 4 test, so it can run that one.
 */
class NetworkGuardRobolectricTest {
    private var mark = 0L

    @Before
    fun markReport() {
        mark = NetworkGuard.mark()
    }

    /** The fixture reaches for the network on purpose; what it records mustn't fail the build. */
    @After
    fun forgetFixtureAttempts() {
        NetworkGuard.forgetSince(mark)
    }

    @Test
    fun `this test JVM resolves host names through the guard, and runs AndroidJUnit4 tests with its runner`() {
        assertTrue(NetworkGuard.isActive())
        assertEquals(
            "com.mwbm.clearlist.testing.networkguard.GuardedRobolectricTestRunner",
            System.getProperty("android.junit.runner"),
        )
    }

    @Test
    fun `a Robolectric test that takes the refusal for being offline still fails, and only that one`() {
        val result = JUnitCore().run(ReachesForTheServerFixture::class.java)

        assertEquals(2, result.runCount)
        val failure = result.failures.single()
        assertEquals("reachesForTheServer", failure.description.methodName)
        assertTrue(failure.message, failure.message.startsWith(NetworkGuard.REFUSAL))
        assertTrue(failure.message, ReachesForTheServerFixture.HOST in failure.message)
    }
}
