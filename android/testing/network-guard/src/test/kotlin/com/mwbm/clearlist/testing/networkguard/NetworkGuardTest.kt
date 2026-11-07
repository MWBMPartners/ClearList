package com.mwbm.clearlist.testing.networkguard

import com.mwbm.clearlist.testing.networkguard.fixtures.HOST
import com.mwbm.clearlist.testing.networkguard.fixtures.SwallowsRefusalJUnit4Fixture
import com.mwbm.clearlist.testing.networkguard.fixtures.SwallowsRefusalJupiterFixture
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.platform.engine.discovery.DiscoverySelectors
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import org.junit.platform.launcher.core.LauncherFactory
import org.junit.platform.launcher.listeners.SummaryGeneratingListener
import org.junit.runner.JUnitCore
import org.junit.runners.BlockJUnit4ClassRunner
import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.Request as JUnitRequest

/** The guard itself: what it lets through, what it refuses, and that a test which swallows the refusal still fails. */
class NetworkGuardTest {
    private var mark = 0L

    @BeforeTest
    fun markReport() {
        mark = NetworkGuard.mark()
    }

    /** These tests reach for the network on purpose; what they record mustn't fail them (or the build). */
    @AfterTest
    fun forgetOwnAttempts() {
        NetworkGuard.forgetSince(mark)
    }

    @Test
    fun `this JVM resolves host names through the guard`() {
        assertTrue(NetworkGuard.isActive())
        // The probe it asks with is never recorded.
        assertNull(NetworkGuard.attemptsSince(mark))
    }

    @Test
    fun `this machine's own names resolve`() {
        assertTrue(InetAddress.getByName("localhost").isLoopbackAddress)
        assertTrue(InetAddress.getByName("app.localhost").isLoopbackAddress)
        InetAddress.getLocalHost()
        assertTrue(InetAddress.getByName("127.0.0.1").isLoopbackAddress)
        assertNull(NetworkGuard.attemptsSince(mark))
    }

    @Test
    fun `any other name is refused and recorded with where it came from`() {
        val refused = assertFailsWith<UnknownHostException> { InetAddress.getByName(HOST) }
        assertTrue(refused.message!!.startsWith(NetworkGuard.REFUSAL))
        val attempts = NetworkGuard.attemptsSince(mark)!!
        assertTrue(attempts.startsWith("- $HOST (thread "), attempts)
        assertTrue("NetworkGuardTest" in attempts, attempts)
    }

    @Test
    fun `an OkHttp request to a real server is refused before anything is sent, and a local server still answers`() {
        val client = OkHttpClient()
        assertFailsWith<UnknownHostException> { client.newCall(Request("https://$HOST/rest/v1/".toHttpUrl())).execute() }
        assertTrue(HOST in NetworkGuard.attemptsSince(mark)!!)
        NetworkGuard.forgetSince(mark)

        MockWebServer().use { server ->
            server.enqueue(MockResponse(body = "ok"))
            server.start()
            client.newCall(Request(server.url("/"))).execute().use { assertEquals("ok", it.body.string()) }
        }
        assertNull(NetworkGuard.attemptsSince(mark))
    }

    @Test
    fun `a JUnit 5 test that takes the refusal for being offline still fails, and only that one`() {
        val summary = SummaryGeneratingListener()
        LauncherFactory.create().execute(
            LauncherDiscoveryRequestBuilder
                .request()
                .selectors(DiscoverySelectors.selectClass(SwallowsRefusalJupiterFixture::class.java))
                .configurationParameter("junit.jupiter.extensions.autodetection.enabled", "true")
                .build(),
            summary,
        )

        assertEquals(2, summary.summary.testsStartedCount)
        assertEquals(1, summary.summary.testsFailedCount)
        val failure = summary.summary.failures.single()
        assertEquals("reachesForTheServer()", failure.testIdentifier.displayName)
        assertTrue(failure.exception.message!!.startsWith(NetworkGuard.REFUSAL))
        assertTrue(HOST in failure.exception.message!!)
    }

    @Test
    fun `a JUnit 4 test that takes the refusal for being offline still fails under the guard's runner, and only that one`() {
        val result =
            JUnitCore().run(JUnitRequest.runner(NetworkGuardedRunner(BlockJUnit4ClassRunner(SwallowsRefusalJUnit4Fixture::class.java))))

        assertEquals(2, result.runCount)
        val failure = result.failures.single()
        assertEquals("reachesForTheServer", failure.description.methodName)
        assertTrue(failure.message.startsWith(NetworkGuard.REFUSAL))
        assertTrue(HOST in failure.message)
    }
}
