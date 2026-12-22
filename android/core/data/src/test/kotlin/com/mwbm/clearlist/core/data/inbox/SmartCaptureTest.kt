package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.model.CaptureOrigin
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.inbox.InboxEnvelope
import com.mwbm.clearlist.core.network.inbox.InboxStateReply
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.UUID

/** iOS `SmartCaptureTests` (A12, UNI-01): where a capture was started, pasted words, and codes without their secrets. */
class SmartCaptureTest {
    @TempDir lateinit var directory: File

    private fun capture(
        outbox: InboxOutbox,
        scope: String = "alice",
        origin: InboxEnvelope.Origin? = null,
        on: Boolean = true,
    ) = InboxAppCapture(outbox, scope = { scope }, smartFilingEnabled = { on }, origin = origin)

    @Test
    fun `where it was started goes in the envelope`() =
        runBlocking {
            val box = InboxOutbox(directory)
            val origin = InboxEnvelope.Origin("list", UUID.randomUUID().toString())
            assertEquals(1, capture(box, origin = origin).savePasted("Sage tiles, 20 x 20").savedCount)
            assertEquals(1, capture(box).savePasted("https://example.org/tile").savedCount)
            val items = box.pendingUpload("alice")
            assertEquals(listOf(InboxOutboxItem.Kind.TEXT, InboxOutboxItem.Kind.URL), items.map { it.kind })
            val envelopes = InboxEnvelopeBuilder.plans(items, box, UUID.randomUUID()).map { it.envelope }
            assertEquals(listOf(origin, null), envelopes.map { it.origin })
            assertTrue("\"origin\"" in envelopes[0].encoded().decodeToString())
            assertFalse("origin" in envelopes[1].encoded().decodeToString())
        }

    @Test
    fun `a stop belongs to its trip and an item is its own origin`() {
        val trip = ClearList(name = "Italy", layout = TripLayout.ITINERARY)
        val stop = ClearList(name = "Rome", parentListId = trip.id, rootListId = trip.id)
        assertEquals(CaptureOrigin("trip", trip.id.toString()), CaptureOrigin.of(stop))
        val item = ListItem(name = "Tile")
        assertEquals(CaptureOrigin("item", item.id.toString()), CaptureOrigin.of(item))
    }

    @Test
    fun `universal is false without the key`() {
        val json = Json { ignoreUnknownKeys = true }

        fun universal(extra: String) = json.decodeFromString(InboxStateReply.serializer(), "{\"unresolved\":0$extra}").universal
        assertTrue(universal(",\"universal\":true"))
        assertFalse(universal(""))
    }

    @Test
    fun `pasting with smart filing off or as a guest saves nothing`() =
        runBlocking {
            val box = InboxOutbox(directory)
            assertTrue(capture(box, on = false).savePasted("x").smartFilingOff)
            assertTrue(capture(box, scope = InboxAppCapture.GUEST_SCOPE).savePasted("x").signInRequired)
        }

    @Test
    fun `codes are kept as text without secrets`() {
        assertEquals("Menu", InboxTextSidecar.adding(emptyList(), "Menu"))
        val codes = listOf("WIFI:T:WPA;S:Cafe;P:pa\\;ss;;", "otpauth://totp/x?secret=AAAA", "5012345678900", "5012345678900")
        assertEquals("Code: WIFI:T:WPA;S:Cafe;;\nCode: 5012345678900\nMenu", InboxTextSidecar.adding(codes, "Menu"))
    }

    @Test
    fun `web addresses read from codes are kept for their account only`() {
        val box = InboxOutbox(directory)
        val links = InboxTextSidecar.webLinks(listOf("https://example.org/menu?utm_source=x", "5012345678900"))
        assertEquals(listOf("https://example.org/menu"), links)
        box.noteCodeLinks("alice", links)
        assertEquals(links, box.codeLinks("alice"))
        assertEquals(emptyList<String>(), box.codeLinks("bob"))
        box.removeAccountData("alice")
        assertEquals(emptyList<String>(), box.codeLinks("alice"))
    }
}
