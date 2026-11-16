package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.BookingEntry
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ScanBalance
import com.mwbm.clearlist.core.network.ScanLimitError
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import okio.Buffer
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS `BookingLiveBackendTests` (BookingImportTests.swift, IOS-T36): the live backend's parse step ([BookingBackend.live],
 * iOS `BookingBackend.liveParse`) over a session whose transport is a stub: the reply is mapped
 * ([SupabaseRpc.bookingResponse]), the allowance it reports is recorded under the lease the request started with ([ScanAllowance]),
 * or refreshed when the reply carries none, and a refused scan records the limit's balance. Never reaches a server.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BookingLiveBackendPortTest {
    private val config = SupabaseConfig("https://example.invalid", "anon")
    private val requests = mutableListOf<Request>()
    private var refreshes = 0

    private class Run(
        val auth: AuthClient,
        val allowance: ScanAllowance,
        val backend: BookingBackend,
    )

    private fun TestScope.run(
        status: Int,
        body: String,
    ): Run = run(HttpTransport { request, _ -> HttpResponse(status, body).also { requests += request } })

    private fun TestScope.run(transport: HttpTransport): Run {
        val session = SupabaseSession("token", "refresh", 4_102_444_800, "00000000-0000-4000-8000-0000000000e5")
        val auth = AuthClient(config, transport, InMemorySessionStore(session), backgroundScope)
        val rpc = SupabaseRpc(config, auth, SupabaseRest(config, auth, InMemoryInviteTokenStore()))
        val allowance =
            ScanAllowance(auth, {
                refreshes++
                ScanBalance(remaining = 3)
            }, backgroundScope)
        val places =
            PlaceSearch(
                backgroundScope,
                { HttpResponse(500, "") },
                { false },
                ServiceGate(InMemoryPreferenceStore(), PlaceSearch.GATE_KEY) {
                    Instant.EPOCH
                },
            )
        val backend = BookingBackend.live(auth, rpc, allowance, places, { null }, { null }, { Instant.parse("2026-05-20T12:00:00Z") })
        return Run(auth, allowance, backend)
    }

    private val bookingBody =
        buildJsonObject {
            put("mode", "booking")
            put("text", "Your booking, long enough to read")
            put("today", "2026-05-20")
        }

    private fun Request.bodyText(): String = Buffer().also { body!!.writeTo(it) }.readUtf8()

    @Test
    fun aReplyWithAnAllowanceIsMappedAndRecordedUnderTheStartingLease() =
        runTest {
            val run =
                run(
                    200,
                    """{"booking":{"entries":[{"kind":"hotel","title":"Ritz"}],"truncated":true},"freeScansRemaining":2,"freeScansPerMonth":4,"resetsAt":"2026-12-01T00:00:00Z"}""",
                )
            val response = run.backend.parse(bookingBody)
            runCurrent()
            assertEquals(listOf("Ritz"), BookingEntry.listFromJson(response.entries).map { it.title })
            assertTrue(response.truncated)
            assertEquals(0, refreshes)
            // Recorded for the account the request began under (a lease the allowance checks is still the current one).
            val balance = assertNotNull(run.allowance.current)
            assertEquals(ScanBalance(remaining = 2, perMonth = 4, resetsAt = Instant.parse("2026-12-01T00:00:00Z")), balance)

            val request = requests.single()
            assertEquals("POST", request.method)
            assertEquals("parse-receipt", request.url.pathSegments.last())
            assertEquals("Bearer token", request.header("Authorization"))
            assertEquals(bookingBody, Json.parseToJsonElement(request.bodyText()) as JsonObject)
        }

    @Test
    fun aReplyWithoutAnAllowanceAsksForTheBalanceInstead() =
        runTest {
            val run = run(200, """{"booking":{"entries":[{"kind":"hotel","title":"Ritz"}]}}""")
            val response = run.backend.parse(bookingBody)
            assertEquals(false, response.truncated, "a missing flag reads as not truncated")
            assertNull(response.balance)
            runCurrent()
            assertEquals(1, refreshes)
            // What the refresh asked for is what's kept, nothing from the reply.
            assertEquals(ScanBalance(remaining = 3), run.allowance.current)
        }

    @Test
    fun aRefusedScanRecordsTheLimitsBalanceAndRethrows() =
        runTest {
            val run = run(402, """{"error":"Used up","code":"scan_limit","freeScansRemaining":0,"freeScansPerMonth":4}""")
            val limit = assertFailsWith<ScanLimitError> { run.backend.parse(bookingBody) }
            runCurrent()
            assertTrue(limit.balance.remaining == 0 && limit.balance.perMonth == 4)
            assertEquals(limit.balance, run.allowance.current)
            assertEquals(0, refreshes)
        }

    @Test
    fun otherFailuresRecordNothing() =
        runTest {
            for ((status, body) in listOf(
                200 to """{"receipt":{"items":[]},"freeScansRemaining":3}""",
                422 to """{"error":"Unsupported mode"}""",
                500 to "{}",
                200 to "not json",
            )) {
                val run = run(status, body)
                assertFailsWith<Exception>("HTTP $status") { run.backend.parse(bookingBody) }
                runCurrent()
                assertNull(run.allowance.current, "HTTP $status")
                assertEquals(0, refreshes, "HTTP $status")
            }
        }

    @Test
    fun theServiceReadsATruncatedLiveReplyAsCutAndOfflineAsUnreached() =
        runTest {
            val live = run(200, """{"booking":{"entries":[{"kind":"hotel","title":"Ritz"}],"truncated":true},"freeScansRemaining":1}""")
            val outcome =
                BookingImporter(
                    live.backend,
                ).read(BookingSource.Text("Your booking, long enough to read"), trip = null, zone = ZoneId.of("Europe/London"))
            val read = assertIs<BookingReadOutcome.Read>(outcome).read
            assertTrue(read.truncated)
            assertEquals(listOf("Ritz"), read.entries.map { it.title })

            val down = run(HttpTransport { _, _ -> throw IOException("The Internet connection appears to be offline.") })
            assertEquals(
                BookingReadOutcome.Failed(BookingImporter.OFFLINE_MESSAGE, refunded = false),
                BookingImporter(down.backend).read(BookingSource.Text("Your booking, long enough to read"), trip = null),
            )
        }
}
