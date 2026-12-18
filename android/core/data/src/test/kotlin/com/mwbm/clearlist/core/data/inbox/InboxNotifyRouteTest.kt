package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.data.SharedListPush
import kotlinx.coroutines.runBlocking
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of iOS InboxNotifyTests (InboxNotifyTests.swift): what a tapped digest or urgent alert opens, and when the background pull runs. */
class InboxNotifyRouteTest {
    @Test
    fun `a tapped digest or urgent alert opens the inbox`() {
        val id = UUID.randomUUID().toString()
        val urgent = assertNotNull(InboxNotifyRoute.of(mapOf("inbox" to "urgent", "importID" to id.uppercase())))
        assertTrue(urgent.kind == "urgent" && urgent.importId == id.lowercase())
        val digest = assertNotNull(InboxNotifyRoute.of(mapOf("inbox" to "digest", "importID" to "not-a-uuid")))
        assertNull(digest.importId)
        assertNull(InboxNotifyRoute.of(mapOf("inbox" to "other")))
        assertNull(InboxNotifyRoute.of(mapOf("listID" to UUID.randomUUID().toString())), "a list alert keeps its own route")

        val requests = InboxNotifyRequests()
        assertNull(requests.consume())
        requests.store(urgent)
        assertEquals(urgent, requests.consume())
        assertNull(requests.consume(), "one tap opens it once")
        requests.store(digest)
        assertEquals(InboxNotifyRoute("digest", null), requests.consume())
        // A list alert never reads a Smart Inbox push: it has no list.
        assertNull(SharedListPush.listId(mapOf("inbox" to "digest")))
    }

    @Test
    fun `the background pull runs only for a signed in account with smart filing on`() =
        runBlocking {
            var pulls = 0
            assertFalse(InboxBackgroundRefresh.pull(enabled = false, scope = "alice") { pulls += 1 })
            assertFalse(InboxBackgroundRefresh.pull(enabled = true, scope = null) { pulls += 1 })
            assertFalse(InboxBackgroundRefresh.pull(enabled = true, scope = "guest") { pulls += 1 })
            assertEquals(0, pulls)
            assertTrue(InboxBackgroundRefresh.pull(enabled = true, scope = "alice") { pulls += 1 })
            assertEquals(1, pulls)
        }

    @Test
    fun `an inbox push shows only a count`() {
        assertEquals(3, InboxNotifyDisplay.count("3 items need a look"))
        assertEquals(1, InboxNotifyDisplay.count("1 item needs a look"))
        assertNull(InboxNotifyDisplay.count("Hotel Lumiere cancelled your stay"))
        assertNull(InboxNotifyDisplay.count("0 items need a look"))
        assertNull(InboxNotifyDisplay.count(null))
    }
}
