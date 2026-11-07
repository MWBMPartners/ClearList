package com.mwbm.clearlist.core.wear

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The messages and the snapshot's entries, pinned: what iOS's dictionaries carry (WatchConnectivityManager.swift:76-80,
 * :100, :111-145; ServicesWatchConnectivityService.swift:84-90, :151-160, :202-226), as the phone and the watch read
 * them.
 */
class WatchMessagesTest {
    private val operation = UUID.fromString("0a1b2c3d-0000-4000-8000-0000000000aa")
    private val toggle =
        WatchToggle(
            listId = "L",
            itemId = "I",
            targetChecked = true,
            requestedAt = Instant.parse("2026-01-01T00:00:00.250Z"),
            sourceId = "S",
            sourceSequence = 7,
        )

    private fun text(message: WatchMessage) = WatchMessage.encode(message).toString(Charsets.UTF_8)

    private fun read(json: String) = WatchMessage.decode(json.toByteArray())

    @Test
    fun `a tick is written with iOS's keys and read back`() {
        val message = WatchMessage.Toggle(toggle, "alice", operation)
        assertEquals(
            """{"type":"toggle","listID":"L","itemID":"I","isChecked":true,"requestedAt":1767225600.25,"accountScope":"alice",""" +
                """"operationID":"0A1B2C3D-0000-4000-8000-0000000000AA","sourceID":"S","sourceSequence":7}""",
            text(message),
        )
        assertEquals(message, WatchMessage.decode(WatchMessage.encode(message)))
        // As iOS's `JSONSerialization` writes the same dictionary (sorted keys).
        assertEquals(
            message,
            read(
                """{"accountScope":"alice","isChecked":true,"itemID":"I","listID":"L",""" +
                    """"operationID":"0A1B2C3D-0000-4000-8000-0000000000AA",""" +
                    """"requestedAt":1767225600.25,"sourceID":"S","sourceSequence":7,"type":"toggle"}""",
            ),
        )
    }

    @Test
    fun `a tick without its order, its time or a good time still reads, as the phone reads one`() {
        val before = Instant.now()
        val bare =
            assertIs<WatchMessage.Toggle>(
                read("""{"type":"toggle","listID":"L","itemID":"I","isChecked":false,"accountScope":"a","operationID":"$operation"}"""),
            )
        assertNull(bare.toggle.sourceId)
        assertNull(bare.toggle.sourceSequence)
        assertEquals(operation, bare.operationId)
        // A missing time is now.
        assertTrue(!bare.toggle.requestedAt.isBefore(before))
        val huge =
            assertIs<WatchMessage.Toggle>(
                read(
                    """{"type":"toggle","listID":"L","itemID":"I","isChecked":false,"accountScope":"a","operationID":"$operation","requestedAt":1e300}""",
                ),
            )
        assertTrue(!huge.toggle.requestedAt.isBefore(before))
    }

    @Test
    fun `a tick missing what the phone needs is not a message`() {
        val id = "0A1B2C3D-0000-4000-8000-0000000000AA"
        assertNull(read("""{"type":"toggle","itemID":"I","isChecked":true,"accountScope":"a","operationID":"$id"}"""))
        assertNull(read("""{"type":"toggle","listID":"L","itemID":"I","isChecked":"true","accountScope":"a","operationID":"$id"}"""))
        assertNull(read("""{"type":"toggle","listID":"L","itemID":"I","isChecked":true,"operationID":"$id"}"""))
        assertNull(read("""{"type":"toggle","listID":"L","itemID":"I","isChecked":true,"accountScope":"a","operationID":"not-a-uuid"}"""))
        assertNull(read("""{"type":"toggle","listID":"L","itemID":"I","isChecked":true,"accountScope":"a"}"""))
        assertNull(read("""{"type":"somethingNew"}"""))
        assertNull(read("""{"listID":"L"}"""))
        assertNull(read("[]"))
        assertNull(read("not json"))
    }

    @Test
    fun `a sync request and the phone's answers are written with iOS's keys`() {
        assertEquals("""{"type":"requestSync"}""", text(WatchMessage.RequestSync))
        assertEquals(WatchMessage.RequestSync, read("""{"type":"requestSync"}"""))
        val accepted = WatchMessage.Receipt(true, operation, "alice")
        assertEquals(
            """{"type":"queueAccepted","operationID":"0A1B2C3D-0000-4000-8000-0000000000AA","accountScope":"alice"}""",
            text(accepted),
        )
        assertEquals(accepted, WatchMessage.decode(WatchMessage.encode(accepted)))
        val rejected = WatchMessage.Receipt(false, operation, "bob", WatchInboxError.ACCOUNT_CHANGED.message)
        assertEquals(
            """{"type":"queueRejected","message":"Your Clearlist account changed. Reopen this action and try again.",""" +
                """"operationID":"0A1B2C3D-0000-4000-8000-0000000000AA","accountScope":"bob"}""",
            text(rejected),
        )
        assertEquals(rejected, WatchMessage.decode(WatchMessage.encode(rejected)))
        // Older phones name no tick (iOS `PhoneToggleReceipt`).
        assertEquals(WatchMessage.Receipt(false, null, null, "Busy"), read("""{"type":"queueRejected","message":"Busy"}"""))
    }

    @Test
    fun `the lists' entries carry iOS's keys, and a snapshot without an account is ignored`() {
        val lists = WatchSnapshotJson.encode(emptyList())
        val context = PhoneListsContext("alice", lists, "g", 12.5)
        assertEquals(setOf("lists", "accountScope", "groceryListID", "timestamp"), context.toMap().keys)
        assertContentEquals(lists, context.toMap()["lists"] as ByteArray)
        assertEquals(context, PhoneListsContext.of(context.toMap()))
        assertEquals(emptyList(), PhoneListsContext.of(context.toMap())?.decodedLists())
        assertNull(PhoneListsContext.of(mapOf("lists" to lists, "groceryListID" to "g")))
        // Signed out: "" and no lists; a missing grocery list is "".
        val signedOut = PhoneListsContext.of(mapOf("accountScope" to ""))
        assertEquals(PhoneListsContext("", null, "", 0.0), signedOut)
        assertNull(signedOut?.decodedLists())
    }

    @Test
    fun `ids are written upper case and read in any case, times as seconds`() {
        assertEquals("0A1B2C3D-0000-4000-8000-0000000000AA", WatchMessage.uuidString(operation))
        assertEquals(operation, WatchMessage.parseUuid("0a1b2c3d-0000-4000-8000-0000000000AA"))
        assertNull(WatchMessage.parseUuid("0a1b2c3d00004000800000000000aa"))
        assertEquals(1767225600.25, WatchMessage.seconds(Instant.parse("2026-01-01T00:00:00.250Z")))
        assertEquals(Instant.parse("2026-01-01T00:00:00.250Z"), WatchMessage.instant(1767225600.25))
        assertNull(WatchMessage.instant(Double.NaN))
        assertNull(WatchMessage.instant(Double.POSITIVE_INFINITY))
        assertNull(WatchMessage.instant(1e300))
    }
}
