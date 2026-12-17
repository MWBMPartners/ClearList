package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.network.inbox.InboxCaptureKey
import com.mwbm.clearlist.core.network.inbox.InboxOutboxError
import com.mwbm.clearlist.core.network.inbox.InboxOutboxException
import java.io.File
import java.io.RandomAccessFile
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

/** Ports of iOS InboxOutboxTests (ClearlistTests/InboxOutboxTests.swift), under the same names. */
class InboxOutboxTest {
    private val roots = ArrayList<File>()

    @AfterTest
    fun cleanUp() {
        roots.forEach { it.deleteRecursively() }
    }

    private fun directory(): File = createTempDirectory("outbox").toFile().also { roots.add(it) }

    private fun outbox(): InboxOutbox = InboxOutbox(File(directory(), "outbox"))

    private fun failure(block: () -> Unit): InboxOutboxError = assertFailsWith<InboxOutboxException>(block = block).error

    @Test
    fun `enqueue persists across reopen`() {
        val box = outbox()
        val capture = UUID.randomUUID()
        val text = box.enqueueText("Booking ref ABC123", "alice", capture)
        val link = box.enqueueUrl("https://example.com/recipe", "alice", capture)
        val reopened = InboxOutbox(box.directory)
        val items = reopened.pendingUpload("alice")
        assertEquals(setOf(text.id, link.id), items.map { it.id }.toSet())
        assertTrue(items.all { it.status == InboxStatus.LOCAL_PENDING && it.captureId == capture })
        val payload = assertNotNull(reopened.payloadFile(text))
        assertEquals("Booking ref ABC123", payload.readText())
        assertNull(reopened.payloadFile(link))
    }

    @Test
    fun `rejects empty text and non web URLs`() {
        val box = outbox()
        assertEquals(InboxOutboxError.INVALID_INPUT, failure { box.enqueueText("  \n", "a", UUID.randomUUID()) })
        assertEquals(InboxOutboxError.INVALID_INPUT, failure { box.enqueueUrl("file:///etc/passwd", "a", UUID.randomUUID()) })
    }

    @Test
    fun `file is streamed with hash and size cap`() {
        val box = outbox()
        val source = File(directory(), "src.pdf")
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        source.writeBytes(bytes)
        val item = box.enqueueFile(source, "../Booking.pdf", "application/pdf", "alice", UUID.randomUUID())
        assertEquals("Booking.pdf", item.fileName)
        assertEquals(200_000, item.byteCount)
        assertEquals(64, item.sha256?.length)
        assertContentEquals(bytes, assertNotNull(box.payloadFile(item)).readBytes())
        // Over the cap: refused and nothing left behind.
        val big = File(directory(), "big")
        RandomAccessFile(big, "rw").use { it.setLength(InboxOutbox.MAX_FILE_BYTES + 1) }
        assertEquals(InboxOutboxError.TOO_LARGE, failure { box.enqueueFile(big, null, null, "alice", UUID.randomUUID()) })
        assertEquals(1, box.items("alice").size)
        assertEquals(1, File(box.directory, "files").list()?.size)
    }

    @Test
    fun `states move forward and filed is final`() {
        val box = outbox()
        val item = box.enqueueText("hello", "alice", UUID.randomUUID())
        val importId = UUID.randomUUID()
        assertEquals(importId, box.move(item.id, "alice", InboxStatus.RECEIVED, importId = importId).importId)
        box.move(item.id, "alice", InboxStatus.PROCESSING)
        box.move(item.id, "alice", InboxStatus.NEEDS_REVIEW)
        assertEquals(1, box.unresolvedCount("alice"))
        box.move(item.id, "alice", InboxStatus.FILED)
        assertEquals(InboxOutboxError.INVALID_MOVE, failure { box.move(item.id, "alice", InboxStatus.QUEUED) })
        assertTrue(box.pendingUpload("alice").isEmpty())
    }

    @Test
    fun `failed item keeps error and can retry`() {
        val box = outbox()
        val item = box.enqueueText("hello", "alice", UUID.randomUUID())
        box.recordAttempt(item.id, "alice")
        val failed = box.move(item.id, "alice", InboxStatus.FAILED, error = "unavailable")
        assertTrue(failed.lastError == "unavailable" && failed.attempts == 1)
        val retried = box.move(item.id, "alice", InboxStatus.LOCAL_PENDING)
        assertNull(retried.lastError)
        assertFalse(InboxStatus.LOCAL_PENDING.isConfirmedByServer)
    }

    @Test
    fun `status model rules`() {
        assertEquals(9, InboxStatus.entries.size)
        assertEquals(InboxStatus.NEEDS_REVIEW, InboxStatus.fromServerStatus("needs_review"))
        assertNull(InboxStatus.fromServerStatus("ready"))
        assertEquals(InboxStatus.CONSENT_HELD, InboxStatus.fromServerStatus("consent_held"))
        assertTrue(InboxStatus.CONSENT_HELD.isUnresolved && InboxStatus.CONSENT_HELD.isConfirmedByServer)
        assertEquals(InboxStatus.QUOTA_HELD, InboxStatus.fromRaw("quota_held"))
        assertEquals("Saved on Device", InboxStatus.LOCAL_PENDING.label)
        assertEquals("Received", InboxStatus.RECEIVED.label)
        assertEquals("Organised", InboxStatus.FILED.label)
        assertFalse(InboxStatus.LOCAL_PENDING.canMove(InboxStatus.FILED))
        assertTrue(InboxStatus.QUOTA_HELD.canMove(InboxStatus.QUEUED))
        for (status in InboxStatus.entries) assertTrue(!InboxStatus.FILED.canMove(status) || status == InboxStatus.FILED)
    }

    @Test
    fun `concurrent writers through the lock lose nothing`() {
        val box = outbox()
        val writers = 8
        val perWriter = 10
        val pool = Executors.newFixedThreadPool(writers)
        val start = CountDownLatch(1)
        val results =
            (0 until writers).map { writer ->
                pool.submit {
                    // Each task opens its own handle on the same directory, as a separate process would.
                    val mine = InboxOutbox(box.directory)
                    start.await()
                    for (n in 0 until perWriter) mine.enqueueText("w$writer-$n", "alice", UUID.randomUUID())
                }
            }
        start.countDown()
        results.forEach { it.get() }
        pool.shutdown()
        val items = box.items("alice")
        assertEquals(writers * perWriter, items.size)
        assertEquals(writers * perWriter, items.map { it.id }.toSet().size)
    }

    @Test
    fun `corrupt index reads empty and is preserved on next write`() {
        val box = outbox()
        box.enqueueText("first", "alice", UUID.randomUUID())
        File(box.directory, "outbox.json").writeText("{not json")
        assertTrue(box.items("alice").isEmpty())
        val fresh = box.enqueueText("second", "alice", UUID.randomUUID())
        assertEquals(listOf(fresh.id), box.items("alice").map { it.id })
        assertTrue(
            box.directory
                .list()
                .orEmpty()
                .any { it.startsWith("outbox.corrupt-") },
        )
    }

    @Test
    fun `accounts are scoped`() {
        val box = outbox()
        val alice = box.enqueueText("a", "alice", UUID.randomUUID())
        val bob = box.enqueueText("b", "bob", UUID.randomUUID())
        assertEquals(listOf(alice.id), box.items("alice").map { it.id })
        assertNull(box.item(alice.id, "bob"))
        assertEquals(InboxOutboxError.NOT_FOUND, failure { box.move(alice.id, "bob", InboxStatus.RECEIVED) })
        assertFalse(box.remove(alice.id, "bob"))
        box.removeAccountData("alice")
        assertTrue(box.items("alice").isEmpty())
        assertFalse(assertNotNull(box.payloadFile(alice)).exists())
        assertEquals(listOf(bob.id), box.items("bob").map { it.id })
    }

    @Test
    fun `filed items are swept after their retention`() {
        val box = outbox()
        val item = box.enqueueText("x", "alice", UUID.randomUUID())
        box.move(item.id, "alice", InboxStatus.RECEIVED)
        box.move(item.id, "alice", InboxStatus.FILED)
        assertEquals(0, box.sweepFiled(1.hours))
        assertEquals(1, box.sweepFiled(1.hours, Instant.now().plusSeconds(7200)))
        assertTrue(box.items("alice").isEmpty())
    }

    @Test
    fun `an enqueued item is whole in the index or not there at all`() {
        // Atomic writes: the index is replaced through a temporary file, so no half-written index is ever left behind.
        val box = outbox()
        repeat(5) { box.enqueueText("note $it", "alice", UUID.randomUUID()) }
        assertFalse(File(box.directory, "outbox.json.tmp").exists())
        assertEquals(5, InboxOutbox(box.directory).items("alice").size)
        assertTrue(File(box.directory, "files").list().orEmpty().none { it.endsWith(".part") })
    }

    @Test
    fun `the key a header holds splits at its first dot`() {
        assertNull(InboxCaptureKey.parse("nodot"))
        assertEquals("a.b", InboxCaptureKey.parse("id.a.b")?.secret)
        assertEquals("k2.newer", InboxCaptureKey("k2", "newer").headerValue)
        assertFalse("newer" in InboxCaptureKey("k2", "newer").toString())
    }
}
