package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.network.InMemoryInboxCaptureKeyStore
import com.mwbm.clearlist.core.network.inbox.InboxBackoff
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKey
import com.mwbm.clearlist.core.network.inbox.InboxEndpoint
import com.mwbm.clearlist.core.network.inbox.InboxHttp
import com.mwbm.clearlist.core.network.inbox.InboxRequest
import com.mwbm.clearlist.core.network.inbox.InboxResponse
import com.mwbm.clearlist.core.network.inbox.InboxUploadOutcome
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** What the scripted server does with a request. */
private sealed interface Behavior {
    class Respond(
        val status: Int,
        val body: String,
        val headers: Map<String, String> = emptyMap(),
    ) : Behavior

    class Fail(
        val message: String,
    ) : Behavior

    /** Never answers until the call is cancelled. */
    data object Hang : Behavior
}

/** A scripted server standing for the stub `URLProtocol` of iOS InboxUploaderTests: requests are recorded. */
private class ScriptedInboxServer : InboxHttp {
    @Volatile var handler: (InboxRequest) -> Behavior = { Behavior.Fail("not scripted") }
    val requests = CopyOnWriteArrayList<InboxRequest>()
    val bodies = CopyOnWriteArrayList<Int>()
    val arrived = CompletableDeferred<Unit>()

    override suspend fun post(request: InboxRequest): InboxResponse {
        requests.add(request)
        bodies.add(request.body.readBytes().size)
        arrived.complete(Unit)
        return when (val behavior = handler(request)) {
            is Behavior.Respond -> InboxResponse(behavior.status, behavior.body, behavior.headers["Retry-After"])
            is Behavior.Fail -> throw IOException(behavior.message)
            Behavior.Hang -> awaitCancellation()
        }
    }
}

/** A mutable clock the uploader and the outbox read, so backoff is tested without waiting. */
private class TestClock(
    private var current: Instant = Instant.now(),
) {
    fun now(): Instant = current

    fun advance(seconds: Long) {
        current = current.plusSeconds(seconds)
    }
}

/**
 * Ports of iOS InboxUploaderTests (ClearlistTests/InboxUploaderTests.swift), under the same names: offline, 401, 2xx with the
 * import id, a 200 replay, retry with backoff, and cancel, against a scripted server and a real outbox on disk.
 */
class InboxUploaderTest {
    private val scope = "alice"
    private val roots = ArrayList<File>()

    @AfterTest
    fun cleanUp() {
        roots.forEach { it.deleteRecursively() }
    }

    private inner class Harness(
        key: InboxCaptureKey? = InboxCaptureKey("kid", "s3cret"),
    ) {
        val clock = TestClock()
        val server = ScriptedInboxServer()
        val prefs = InMemoryPreferenceStore()
        val outbox = InboxOutbox(File(createTempDirectory("inbox-up").toFile().also { roots.add(it) }, "outbox"), clock::now)
        val keyStore = if (key == null) InMemoryInboxCaptureKeyStore() else InMemoryInboxCaptureKeyStore(scope to key)
        val uploader =
            InboxUploader(
                outbox,
                keyStore,
                server,
                prefs,
                clock = clock::now,
                jitter = { 1.0 },
            )
        val flag get() = InboxCaptureKeyFlag(prefs)

        fun queueText(text: String = "Hotel Lisbon, 1 March"): InboxOutboxItem = outbox.enqueueText(text, scope, UUID.randomUUID())

        fun stored(item: InboxOutboxItem): InboxOutboxItem = assertNotNull(outbox.item(item.id, scope))
    }

    private fun okBody(
        item: InboxOutboxItem,
        importId: UUID,
    ) = """{"imports":[{"item_id":"${item.id}","import_id":"$importId"}]}"""

    // MARK: 2xx

    @Test
    fun `a two hundred two makes the item received with its import ID`() =
        runBlocking {
            val h = Harness()
            val item = h.queueText()
            val importId = UUID.randomUUID()
            val body = okBody(item, importId)
            h.server.handler = { Behavior.Respond(202, body) }

            val report = h.uploader.drain(scope)
            assertEquals(1, report.started)
            val stored = h.stored(item)
            assertEquals(InboxStatus.RECEIVED, stored.status)
            assertEquals(importId, stored.importId)
            assertTrue(h.outbox.pendingUpload(scope).isEmpty())

            val request = h.server.requests.first()
            assertEquals("kid.s3cret", request.headers["X-ClearList-Capture"])
            assertEquals(InboxEndpoint.PRODUCTION.anonKey, request.headers["apikey"])
            assertTrue(request.contentType.startsWith("multipart/form-data; boundary="))
            assertNull(request.headers["Authorization"])
            assertEquals(InboxEndpoint.PRODUCTION.url, request.url)
            // The body file is gone once the answer is in.
            assertFalse(request.body.exists())
        }

    @Test
    fun `a replay that returns two hundred for the same IDs still confirms the item`() =
        runBlocking {
            val h = Harness()
            val item = h.queueText()
            val importId = UUID.randomUUID()
            val body = okBody(item, importId)
            // First the answer is lost (a network error after the server stored it), then the replay answers 200.
            val calls = AtomicInteger()
            h.server.handler = { if (calls.incrementAndGet() == 1) Behavior.Fail("connection lost") else Behavior.Respond(200, body) }
            h.uploader.drain(scope)
            assertEquals(InboxStatus.LOCAL_PENDING, h.stored(item).status)

            h.clock.advance(60)
            h.uploader.drain(scope)
            val stored = h.stored(item)
            assertTrue(stored.status == InboxStatus.RECEIVED && stored.importId == importId)
            // Same item and capture ids both times: the server deduplicates on them.
            assertEquals(2, h.server.requests.size)
            assertEquals(h.server.bodies[0], h.server.bodies[1])
        }

    @Test
    fun `a body that does not parse still confirms on the two hundred one`() =
        runBlocking {
            val h = Harness()
            val item = h.queueText()
            h.server.handler = { Behavior.Respond(202, "ok") }
            h.uploader.drain(scope)
            val stored = h.stored(item)
            assertTrue(stored.status == InboxStatus.RECEIVED && stored.importId == null)
        }

    // MARK: Offline

    @Test
    fun `offline leaves the item saved on device and waits before trying again`() =
        runBlocking {
            val h = Harness()
            val item = h.queueText()
            h.server.handler = { Behavior.Fail("offline") }
            h.uploader.drain(scope)
            val stored = h.stored(item)
            assertEquals(InboxStatus.LOCAL_PENDING, stored.status)
            assertEquals(1, stored.attempts)
            assertEquals("Saved on Device", stored.status.label)
            // Backing off: an immediate drain sends nothing.
            val again = h.uploader.drain(scope)
            assertTrue(again.started == 0 && again.waiting == 1)
            assertEquals(1, h.server.requests.size)
        }

    // MARK: 401

    @Test
    fun `a four oh one keeps the item pending and flags the key for re-registration`() =
        runBlocking {
            val h = Harness()
            val item = h.queueText()
            h.server.handler = { Behavior.Respond(401, """{"error":"unauthenticated","retryable":true}""") }
            h.uploader.drain(scope)
            assertEquals(InboxStatus.LOCAL_PENDING, h.stored(item).status)
            assertTrue(h.flag.isFlagged(scope))
            assertFalse(h.flag.isFlagged("bob"))

            // Nothing more is sent for this account until the key is re-registered.
            val held = h.uploader.drain(scope)
            assertTrue(held.skipped == InboxDrainReport.Skip.NEEDS_REGISTRATION && held.started == 0)
            assertEquals(1, h.server.requests.size)

            // A new key is registered, the flag is cleared and the outbox drains: the item goes.
            val body = okBody(item, UUID.randomUUID())
            h.server.handler = { Behavior.Respond(202, body) }
            h.flag.clear(scope)
            val resumed = h.uploader.drain(scope)
            assertEquals(1, resumed.started)
            assertEquals(InboxStatus.RECEIVED, h.stored(item).status)
        }

    @Test
    fun `without a capture key nothing is sent and the item stays pending`() =
        runBlocking {
            val h = Harness(key = null)
            val item = h.queueText()
            h.server.handler = { Behavior.Respond(202, "{}") }
            val report = h.uploader.drain(scope)
            assertEquals(InboxDrainReport.Skip.NO_KEY, report.skipped)
            assertTrue(h.server.requests.isEmpty())
            assertEquals(InboxStatus.LOCAL_PENDING, h.stored(item).status)
        }

    // MARK: Retry and backoff

    @Test
    fun `server errors back off thirty seconds then double and then succeed`() =
        runBlocking {
            val h = Harness()
            val item = h.queueText()
            val body = okBody(item, UUID.randomUUID())
            val calls = AtomicInteger()
            h.server.handler = {
                if (calls.incrementAndGet() <
                    3
                ) {
                    Behavior.Respond(503, """{"error":"unavailable","retryable":true}""")
                } else {
                    Behavior.Respond(202, body)
                }
            }
            h.uploader.drain(scope)
            assertEquals(1, h.stored(item).attempts)

            h.clock.advance(29)
            assertEquals(0, h.uploader.drain(scope).started) // still inside the 30 s wait
            h.clock.advance(2)
            assertEquals(1, h.uploader.drain(scope).started) // 31 s: sent again, fails again
            assertEquals(2, h.stored(item).attempts)

            h.clock.advance(59)
            assertEquals(0, h.uploader.drain(scope).started) // the second wait is 60 s
            h.clock.advance(2)
            assertEquals(1, h.uploader.drain(scope).started)
            assertEquals(InboxStatus.RECEIVED, h.stored(item).status)
            assertEquals(3, h.server.requests.size)
        }

    @Test
    fun `a Retry-After longer than the backoff is honoured`() =
        runBlocking {
            val h = Harness()
            val item = h.queueText()
            h.server.handler = { Behavior.Respond(429, """{"error":"rate_limited","retryable":true}""", mapOf("Retry-After" to "600")) }
            h.uploader.drain(scope)
            h.clock.advance(300)
            assertEquals(0, h.uploader.drain(scope).started)
            h.clock.advance(301)
            assertEquals(1, h.uploader.drain(scope).started)
            assertEquals(InboxStatus.LOCAL_PENDING, h.stored(item).status)
        }

    @Test
    fun `after a day of failures the item becomes failed so the user is asked`() =
        runBlocking {
            val h = Harness()
            val item = h.queueText()
            h.server.handler = { Behavior.Respond(503, "") }
            h.uploader.drain(scope)
            h.clock.advance(InboxBackoff.giveUpAfter.inWholeSeconds + 120)
            h.uploader.drain(scope)
            val stored = h.stored(item)
            assertEquals(InboxStatus.FAILED, stored.status)
            assertEquals("unavailable", stored.lastError)
        }

    @Test
    fun `a request the server refuses for good fails at once with the error code`() =
        runBlocking {
            val h = Harness()
            val item = h.queueText()
            h.server.handler = { Behavior.Respond(413, """{"error":"too_large","retryable":false}""") }
            h.uploader.drain(scope)
            val stored = h.stored(item)
            assertTrue(stored.status == InboxStatus.FAILED && stored.lastError == "too_large")
            assertTrue(h.outbox.pendingUpload(scope).isEmpty())
            // "Try Again" puts it back in the queue.
            h.uploader.retry(item.id, scope)
            assertEquals(InboxStatus.LOCAL_PENDING, h.stored(item).status)
        }

    // MARK: Cancel

    @Test
    fun `cancel stops the upload and the item is not sent again`() =
        runBlocking {
            val h = Harness()
            val item = h.queueText()
            h.server.handler = { Behavior.Hang }
            val drain = async { h.uploader.drain(scope) }
            h.server.arrived.await()
            h.uploader.cancel(setOf(item.id), scope)
            assertEquals(1, drain.await().started)
            val stored = h.stored(item)
            assertTrue(stored.status == InboxStatus.FAILED && stored.lastError == "cancelled")
            assertEquals(0, stored.attempts)
            assertEquals(0, h.uploader.drain(scope).started)
            assertEquals(1, h.server.requests.size)
        }

    // S2-22 (P1-L3): iOS cancelAllStopsOnlyThatAccountsSendsAndRemovesTheirBodyFiles.
    @Test
    fun `cancel all stops only that accounts sends and removes their body files`() =
        runBlocking {
            val h = Harness()
            h.keyStore.save(InboxCaptureKey("kid", "s3cret"), "bob")
            val mine = h.queueText("my own hotel booking")
            val theirs = h.outbox.enqueueText("bob's note", "bob", UUID.randomUUID())
            h.server.handler = { Behavior.Hang }
            val bodies = h.outbox.uploadsDirectory
            val aliceDrain = async { h.uploader.drain(scope) }
            withTimeout(5_000) { while (h.server.requests.size < 1) delay(10) }
            // One drain runs at a time, so Bob's waits behind Alice's until hers is cancelled; his own send must then go out.
            val bobDrain = async { h.uploader.drain("bob") }
            delay(50)
            assertEquals(1, bodies.list().orEmpty().size)

            h.uploader.cancelAll(scope)

            // Alice's send is cancelled and her body gone; Bob's send starts and his body stays; nothing moved to failed.
            assertEquals(1, aliceDrain.await().started)
            withTimeout(5_000) { while (h.server.requests.size < 2) delay(10) }
            assertEquals(1, bodies.list().orEmpty().size)
            assertTrue(bobDrain.isActive)
            assertEquals(InboxStatus.LOCAL_PENDING, h.stored(mine).status)
            assertEquals(InboxStatus.LOCAL_PENDING, assertNotNull(h.outbox.item(theirs.id, "bob")).status)

            h.uploader.cancelAll("bob")
            assertEquals(1, bobDrain.await().started)
            assertTrue(bodies.list().orEmpty().isEmpty())
        }

    // The queued side of the same rule: a drain waiting its turn when the account is cancelled sends nothing.
    @Test
    fun `cancel all also stops a drain that is waiting its turn`() =
        runBlocking {
            val h = Harness()
            val item = h.queueText()
            h.server.handler = { Behavior.Hang }
            val first = async { h.uploader.drain(scope) }
            h.server.arrived.await()
            val second = async { h.uploader.drain(scope) }
            delay(50)
            h.uploader.cancelAll(scope)
            first.await()
            assertEquals(0, second.await().started)
            assertEquals(1, h.server.requests.size)
            assertEquals(InboxStatus.LOCAL_PENDING, h.stored(item).status)
        }

    @Test
    fun `cancelling one item of a request sends the others again`() =
        runBlocking {
            val h = Harness()
            val capture = UUID.randomUUID()
            val first = h.outbox.enqueueText("first note", scope, capture)
            val second = h.outbox.enqueueText("second note", scope, capture)
            h.server.handler = { Behavior.Hang }
            val drain = async { h.uploader.drain(scope) }
            h.server.arrived.await()
            h.uploader.cancel(setOf(first.id), scope)
            assertEquals(1, drain.await().started) // one request carries both
            assertEquals(InboxStatus.FAILED, h.stored(first).status)
            assertEquals(InboxStatus.LOCAL_PENDING, h.stored(second).status)

            val body = okBody(second, UUID.randomUUID())
            h.server.handler = { Behavior.Respond(202, body) }
            assertEquals(1, h.uploader.drain(scope).started)
            assertEquals(InboxStatus.RECEIVED, h.stored(second).status)
            assertEquals(InboxStatus.FAILED, h.stored(first).status)
        }

    // MARK: Pure mapping and helpers

    @Test
    fun `responses map to the contracts client actions`() {
        fun map(
            status: Int,
            body: String = "",
            retryAfter: String? = null,
        ) = InboxUploadOutcome.map(status, body, retryAfter)
        assertEquals(InboxUploadOutcome.Confirmed(emptyMap()), map(202))
        assertEquals(InboxUploadOutcome.Confirmed(emptyMap()), map(200))
        assertEquals(InboxUploadOutcome.Unauthenticated, map(401))
        assertEquals(InboxUploadOutcome.Retry(null, "not_enabled"), map(403, """{"error":"not_enabled"}"""))
        assertEquals(InboxUploadOutcome.Retry(120.seconds, "rate_limited"), map(429, "", "120"))
        assertEquals(InboxUploadOutcome.Retry(null, "unavailable"), map(503))
        assertEquals(InboxUploadOutcome.Rejected("invalid_envelope"), map(400, """{"error":"invalid_envelope"}"""))
        assertEquals(InboxUploadOutcome.Rejected("idempotency_conflict"), map(409, """{"error":"idempotency_conflict"}"""))
        assertEquals(InboxUploadOutcome.Rejected("too_large"), map(413))
        assertEquals(InboxUploadOutcome.Rejected("unsupported_type"), map(415))
        // An error body can't smuggle a message in: odd codes are ignored.
        assertEquals(InboxUploadOutcome.Rejected("invalid_envelope"), map(400, """{"error":"Bad thing: user@example.com"}"""))
    }

    @Test
    fun `backoff doubles from thirty seconds and caps at an hour`() {
        assertEquals(30.seconds, InboxBackoff.delay(1))
        assertEquals(60.seconds, InboxBackoff.delay(2))
        assertEquals(120.seconds, InboxBackoff.delay(3))
        assertEquals(60.minutes, InboxBackoff.delay(8))
        assertEquals(60.minutes, InboxBackoff.delay(99))
    }

    @Test
    fun `smart filing is off unless the setting writes it`() =
        runBlocking {
            val settings = InMemoryAppSettings()
            assertFalse(InboxSmartFiling.isEnabled(settings))
            InboxSmartFiling.setEnabled(settings, true)
            assertTrue(InboxSmartFiling.isEnabled(settings))
            InboxSmartFiling.setEnabled(settings, false)
            assertFalse(InboxSmartFiling.isEnabled(settings))
        }
}
