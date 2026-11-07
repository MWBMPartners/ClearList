package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * What the start-up asks of the stores (M14c): the preferences, the settings and the secrets are read together on the
 * storage threads, not one after another on the thread that first needs one, and each is still read when handed out.
 */
class StorageOpeningTest {
    private val storage = Executors.newFixedThreadPool(3) { Thread(it, "storage") }
    private val scope = CoroutineScope(SupervisorJob() + storage.asCoroutineDispatcher())

    @After
    fun tearDown() {
        scope.cancel()
        storage.shutdownNow()
        // No storage thread outlives the test (a read left waiting at the barrier is interrupted).
        assertTrue("storage threads still running", storage.awaitTermination(10, TimeUnit.SECONDS))
    }

    @Test
    fun `the three reads run together, off the thread that asks`() {
        // Each read waits until all three have started: read one after another, they never would, and each fails.
        val allStarted = CyclicBarrier(3)
        val threads = Collections.synchronizedList(mutableListOf<String>())

        fun read() {
            // Coroutines' debug mode names the coroutine after the thread's name ("storage @coroutine#12").
            threads += Thread.currentThread().name.substringBefore(" @")
            allStarted.await(5, TimeUnit.SECONDS)
        }
        val preferences = InMemoryPreferenceStore()
        val settings = InMemoryAppSettings()
        val opening =
            StorageOpening(
                scope,
                openPreferences = {
                    read()
                    preferences
                },
                openSettings = {
                    read()
                    settings
                },
                warmSecrets = { read() },
            )

        assertSame(preferences, opening.preferences())
        assertSame(settings, opening.settings())
        assertEquals(listOf("storage", "storage", "storage"), threads.toList())
    }

    @Test
    fun `each store is read once, and handed out again at once`() {
        val reads = AtomicInteger()
        val opening =
            StorageOpening(
                scope,
                openPreferences = {
                    reads.incrementAndGet()
                    InMemoryPreferenceStore()
                },
                openSettings = {
                    reads.incrementAndGet()
                    InMemoryAppSettings()
                },
                warmSecrets = {},
            )

        assertSame(opening.preferences(), opening.preferences())
        assertSame(opening.settings(), opening.settings())
        assertEquals(2, reads.get())
    }

    @Test
    fun `secrets that can't be read now don't hold the stores up`() {
        val opening =
            StorageOpening(
                scope,
                openPreferences = { InMemoryPreferenceStore() },
                openSettings = { InMemoryAppSettings() },
                warmSecrets = { throw IOException("The Keystore is unavailable") },
            )

        assertTrue(opening.preferences() is InMemoryPreferenceStore)
        assertTrue(opening.settings() is InMemoryAppSettings)
    }

    @Test
    fun `a store that can't be read fails where it's asked for, as opening it did, and the other still opens`() {
        val opening =
            StorageOpening(
                scope,
                openPreferences = { InMemoryPreferenceStore() },
                openSettings = { throw IOException("disk") },
                warmSecrets = {},
            )

        try {
            opening.settings()
            fail("expected the read's failure")
        } catch (e: IOException) {
            assertEquals("disk", e.message)
        }
        assertTrue(opening.preferences() is InMemoryPreferenceStore)
    }
}
