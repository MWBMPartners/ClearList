package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.HomeCardKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeFeedStoreTest {
    private val settings = InMemoryAppSettings()
    private val clock = Clock.fixed(Instant.parse("2026-12-22T09:00:00Z"), ZoneOffset.UTC)

    private fun store(offered: Boolean = true) = HomeFeedStore(settings, V2Switch(settings, offered), clock)

    @Test
    fun `an opened list is counted only while V2 is on`() =
        runTest {
            val id = UUID.randomUUID()
            val store = store()
            store.recordOpen(id)
            assertEquals(
                0,
                store.prefs
                    .first()
                    .use(id.toString(), clock.instant())
                    .count,
            )

            settings.set(AppSetting.V2_SHELL, true)
            store.recordOpen(id)
            assertEquals(
                1,
                store.prefs
                    .first()
                    .use(id.toString(), clock.instant())
                    .count,
            )
        }

    @Test
    fun `a build that doesn't offer V2 keeps it off whatever is stored`() =
        runTest {
            settings.set(AppSetting.V2_SHELL, true)
            assertFalse(V2Switch(settings, isOffered = false).isOn)
            assertTrue(V2Switch(settings, isOffered = true).isOn)
        }

    @Test
    fun `reset keeps the lists used most, and an account leaving forgets everything`() =
        runTest {
            val id = UUID.randomUUID()
            settings.set(AppSetting.V2_SHELL, true)
            val store = store()
            store.recordOpen(id)
            store.change { it.mute(HomeCardKind.LOW_STOCK) }

            store.reset()
            assertTrue(
                store.prefs
                    .first()
                    .mutedKinds
                    .isEmpty(),
            )
            assertEquals(
                1,
                store.prefs
                    .first()
                    .use(id.toString(), clock.instant())
                    .count,
            )

            HomeFeedStore.forget(settings)
            assertEquals(
                0,
                store.prefs
                    .first()
                    .use(id.toString(), clock.instant())
                    .count,
            )
        }
}
