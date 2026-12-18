package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.OcrLine
import com.mwbm.clearlist.core.featureslogic.PhotoRedaction
import com.mwbm.clearlist.core.featureslogic.PhotoRedactionRefused
import com.mwbm.clearlist.core.featureslogic.RedactablePhoto
import com.mwbm.clearlist.core.network.AnthropicReceiptClient
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ClaudeReceiptError
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.core.network.InMemoryAnthropicKeyStore
import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.OkHttpTransport
import com.mwbm.clearlist.core.network.RedactPlan
import com.mwbm.clearlist.core.network.ScanBalance
import com.mwbm.clearlist.core.network.ScanLimitError
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.SupabaseSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.io.IOException
import java.net.UnknownHostException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The AI receipt read and the scan allowance (iOS `ClaudeReceiptService`, `ScanAllowance`) over real HTTP: the
 * `parse-receipt` Edge Function through the app's own `SupabaseRpc`, and the Messages API through
 * [AnthropicReceiptClient], both on one MockWebServer; and the scanner's fallback to the text read on the device.
 */
class ReceiptScanningTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(Job())
    private val now = Instant.parse("2026-10-29T10:00:00Z")
    private val london = ZoneId.of("Europe/London")
    private val keys = InMemoryAnthropicKeyStore()
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
    private val base64 = Base64.getEncoder().encodeToString(jpeg)

    /** What painting the photo gives (never the unpainted bytes): the upload the Edge Function, and a personal-key fallback, get. */
    private val painted = jpeg + byteArrayOf(9, 9)
    private val paintedBase64 = Base64.getEncoder().encodeToString(painted)
    private val digest = "0758d3e6bad84d88a95f4c36403d7d44"
    private val planned = mutableListOf<List<String>>()
    private var planOutcome: () -> RedactPlan = { RedactPlan(1, emptyList(), digest) }
    private val photoLines = listOf("TESCO EXTRA", "MILK 1.65", "TOTAL 1.65")

    /** The replies each path gives, in turn, and every request that arrived. */
    private val edgeReplies = LinkedBlockingQueue<MockResponse>()
    private val anthropicReplies = LinkedBlockingQueue<MockResponse>()
    private val balanceReplies = LinkedBlockingQueue<MockResponse>()
    private val requests = ConcurrentLinkedQueue<RecordedRequest>()

    private lateinit var config: SupabaseConfig
    private lateinit var auth: AuthClient
    private lateinit var allowance: ScanAllowance
    private lateinit var service: ClaudeReceiptService
    private var encodes = 0

    @BeforeTest
    fun start() {
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests += request
                    val queue =
                        when (request.target) {
                            "/functions/v1/parse-receipt" -> edgeReplies
                            "/v1/messages" -> anthropicReplies
                            "/rest/v1/rpc/clearlist_scan_balance" -> balanceReplies
                            else -> null
                        }
                    return queue?.poll(5, TimeUnit.SECONDS) ?: MockResponse.Builder().code(404).build()
                }
            }
        server.start()
        config = SupabaseConfig(server.url("/").toString().trimEnd('/'), "anon-key")
        signIn(SupabaseSession("access-1", "refresh-1", now.epochSecond + 3600, "user-a"))
    }

    @AfterTest
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun signIn(session: SupabaseSession?) {
        auth = AuthClient(config, OkHttpTransport(), InMemorySessionStore(session), scope, clock = { now })
        val rpc = SupabaseRpc(config, auth, SupabaseRest(config, auth, InMemoryInviteTokenStore(), clock = { now }))
        allowance = ScanAllowance(auth, rpc::fetchScanBalance, scope)
        service =
            ClaudeReceiptService(
                auth,
                { image, redaction -> rpc.parseReceipt(image, redaction = redaction) },
                keys,
                AnthropicReceiptClient(OkHttpTransport(), server.url("/v1/messages").toString()),
                allowance,
                PhotoRedaction {
                    planned += it
                    planOutcome()
                },
                clock = { now },
                zone = { london },
            )
    }

    private fun response(
        body: String,
        code: Int = 200,
    ) = MockResponse
        .Builder()
        .code(code)
        .body(body)
        .build()

    private val edgeReceipt =
        """{"receipt":{"storeName":"Tesco","date":"2026-10-14","paymentMethod":null,"subtotal":null,"tax":null,"total":3.15,""" +
            """"items":[{"name":"Tesco British Semi Skimmed Milk 2.272L","normalizedName":"semi skimmed milk","quantity":1,""" +
            """"unitPrice":1.45,"totalPrice":1.45,"confidence":0.97},""" +
            """{"name":"Hovis Soft White Bread 800g","normalizedName":"white bread","quantity":1,""" +
            """"unitPrice":1.7,"totalPrice":1.7,"confidence":0.6}]},"scansUsedToday":2,"scansRemaining":2,""" +
            """"freeScansRemaining":2,"freeScansPerMonth":4,"resetsAt":"2026-11-01T00:00:00Z"}"""

    private val limitReply =
        """{"error":"You've used your 4 free AI scans this month.","code":"scan_limit","freeScansRemaining":0,""" +
            """"freeScansPerMonth":4,"resetsAt":"2026-11-01T00:00:00Z"}"""

    private fun claudeText(json: String) =
        """{"stop_reason":"end_turn","content":[{"type":"thinking","thinking":""},{"type":"text","text":${Json.encodeToString(json)}}]}"""

    private val personalReceipt =
        """```json
        {"storeName":"Sainsbury's","date":"2026-10-21","paymentMethod":"Debit Card","subtotal":null,"tax":null,"total":4.5,
         "items":[{"name":"Sainsbury's Chicken Breast","normalizedName":"chicken breast","quantity":1,"unitPrice":4.5,"totalPrice":4.5,"confidence":0.95}]}
        ```"""

    /** A photo: [raw] as it is (a personal key signed out), [painted] once a plan is applied; none when [raw] is null. */
    private fun photo(
        raw: ByteArray? = jpeg,
        withText: Boolean = true,
    ): ReceiptPhoto =
        object : ReceiptPhoto {
            override suspend fun uploadJpeg(): ByteArray? {
                encodes++
                return raw
            }

            override suspend fun redactable(): RedactablePhoto? =
                raw?.takeIf { withText }?.let {
                    object : RedactablePhoto {
                        override val lines: List<String> = photoLines

                        override suspend fun paint(plan: RedactPlan): ByteArray? {
                            encodes++
                            return painted
                        }
                    }
                }

            override suspend fun recognisedLines(): List<OcrLine> = emptyList()
        }

    private suspend fun parse() = service.parse(photo())

    private fun paths() = requests.map { it.target }

    private fun edgeBody(request: RecordedRequest) = Json.parseToJsonElement(request.body!!.utf8()).jsonObject

    // Signed in: the Edge Function

    @Test
    fun `signed in, the Edge Function reads the receipt and its allowance is recorded`() =
        runBlocking<Unit> {
            edgeReplies += response(edgeReceipt)
            val receipt = parse()
            assertEquals(listOf("/functions/v1/parse-receipt"), paths())
            val request = requests.single()
            assertEquals("Bearer access-1", request.headers["Authorization"])
            // The painted photo, with the OCR text it was planned from and the plan's digest (GDPR sweep DV-02).
            assertEquals(paintedBase64, edgeBody(request)["imageBase64"]!!.jsonPrimitive.content)
            assertEquals("image/jpeg", edgeBody(request)["mimeType"]!!.jsonPrimitive.content)
            assertEquals(photoLines.joinToString("\n"), edgeBody(request)["ocrText"]!!.jsonPrimitive.content)
            val redaction = edgeBody(request)["redaction"]!!.jsonObject
            assertEquals(1, redaction["version"]!!.jsonPrimitive.int)
            assertEquals(digest, redaction["digest"]!!.jsonPrimitive.content)
            assertEquals(listOf(photoLines), planned)
            assertEquals("Tesco", receipt.storeName)
            assertEquals(LocalDate.parse("2026-10-14").atStartOfDay(london).toInstant(), receipt.receiptDate)
            // iOS keeps the Edge Function's missing payment method as "unknown".
            assertEquals("unknown", receipt.paymentMethod)
            assertEquals(3.15, receipt.total)
            // Product keys are re-derived on the device, and a low-confidence line is flagged.
            assertEquals(listOf("semi skimmed milk", "white bread"), receipt.items.map { it.normalizedName })
            assertEquals(listOf(false, true), receipt.items.map { it.needsReview })
            assertEquals(ScanBalance(2, 4, Instant.parse("2026-11-01T00:00:00Z")), allowance.current)
            assertEquals(1, encodes)
        }

    @Test
    fun `an older server sends no allowance, so it is asked for`() =
        runBlocking<Unit> {
            edgeReplies += response(edgeReceipt.substringBefore(""","scansUsedToday"""") + "}")
            balanceReplies += response("""{"freeScansRemaining":1,"freeScansPerMonth":4,"resetsAt":"2026-11-01T00:00:00Z"}""")
            parse()
            withTimeout(5_000) { allowance.balance.first { it != null } }
            assertEquals(ScanBalance(1, 4, Instant.parse("2026-11-01T00:00:00Z")), allowance.current)
            assertEquals(listOf("/functions/v1/parse-receipt", "/rest/v1/rpc/clearlist_scan_balance"), paths())
        }

    @Test
    fun `scans used up without a personal key is a typed refusal, and the empty allowance is recorded`() =
        runBlocking<Unit> {
            edgeReplies += response(limitReply, 402)
            val limit = assertFailsWith<ScanLimitError> { parse() }
            assertTrue(limit.message!!.startsWith("You've used your 4 free AI scans this month. Resets "))
            assertEquals(0, allowance.current?.remaining)
            assertEquals(listOf("/functions/v1/parse-receipt"), paths())
        }

    @Test
    fun `scans used up with a personal key read the same upload with the key`() =
        runBlocking<Unit> {
            keys.save("  sk-ant-personal\t")
            edgeReplies += response(limitReply, 402)
            anthropicReplies += response(claudeText(personalReceipt))
            val receipt = parse()
            assertEquals(listOf("/functions/v1/parse-receipt", "/v1/messages"), paths())
            val direct = requests.last()
            assertEquals("sk-ant-personal", direct.headers["x-api-key"])
            val image =
                Json
                    .parseToJsonElement(direct.body!!.utf8())
                    .jsonObject["messages"]!!
                    .jsonArray[0]
                    .jsonObject["content"]!!
                    .jsonArray[0]
                    .jsonObject["source"]!!
                    .jsonObject["data"]!!
                    .jsonPrimitive.content
            // The same painted upload, never the photo as it was.
            assertEquals(paintedBase64, image)
            assertEquals(1, encodes)
            assertEquals("Sainsbury's", receipt.storeName)
            assertEquals("Debit Card", receipt.paymentMethod)
            assertEquals(listOf("chicken breast"), receipt.items.map { it.normalizedName })
            // The refusal's allowance was still recorded.
            assertEquals(0, allowance.current?.remaining)
        }

    @Test
    fun `too many attempts or a failing Edge Function fall back to the key, other refusals don't`() =
        runBlocking<Unit> {
            keys.save("sk-ant-personal")
            edgeReplies += response("""{"error":"Receipt scan attempt limit reached"}""", 429)
            anthropicReplies += response(claudeText(personalReceipt))
            parse()
            edgeReplies += response("""{"error":"upstream"}""", 502)
            anthropicReplies += response(claudeText(personalReceipt))
            parse()
            assertEquals(listOf("/functions/v1/parse-receipt", "/v1/messages", "/functions/v1/parse-receipt", "/v1/messages"), paths())

            requests.clear()
            edgeReplies += response("""{"error":"Couldn't read this receipt."}""", 422)
            val refused = assertFailsWith<SupabaseError.Http> { parse() }
            assertEquals("Supabase error 422: Couldn't read this receipt.", refused.message)
            edgeReplies += response("""{"error":"Account unavailable"}""", 403)
            assertEquals(SupabaseError.ACCOUNT_UNAVAILABLE_MESSAGE, assertFailsWith<SupabaseError.Http> { parse() }.message)
            assertEquals(listOf("/functions/v1/parse-receipt", "/functions/v1/parse-receipt"), paths())
        }

    @Test
    fun `a personal key that's refused or unreadable fails with iOS's words`() =
        runBlocking<Unit> {
            signIn(null)
            keys.save("sk-ant-wrong")
            anthropicReplies += response("""{"type":"error"}""", 401)
            assertEquals(
                "Invalid API key (401). Check Settings → Receipt AI.",
                assertFailsWith<ClaudeReceiptError.ApiError> { parse() }.message,
            )
            anthropicReplies += response(claudeText("Sorry, I can't read this."))
            assertFailsWith<ClaudeReceiptError.JsonParseFailed> { parse() }
        }

    // Signed out

    @Test
    fun `signed out, only a personal key reads with AI`() =
        runBlocking<Unit> {
            signIn(null)
            assertFalse(service.isConfigured)
            assertFailsWith<ClaudeReceiptError.NoApiKey> { parse() }
            // Nothing was encoded or sent without a way to read it.
            assertEquals(0, encodes)
            assertTrue(requests.isEmpty())

            keys.save("sk-ant-personal")
            assertTrue(service.isConfigured)
            anthropicReplies += response(claudeText(personalReceipt))
            assertEquals("Sainsbury's", parse().storeName)
            assertEquals(listOf("/v1/messages"), paths())
            assertNull(allowance.current)
        }

    // Redaction (GDPR sweep DV-02): nothing unpainted is sent

    private val stale = """{"error":"The photo's redaction is out of date. Please try again.","code":"REDACTION_STALE"}"""

    @Test
    fun `a plan that fails sends no photo, to the server or to a personal key`() =
        runBlocking<Unit> {
            keys.save("sk-ant-personal")
            planOutcome = { throw IOException("offline") }
            val refused = assertFailsWith<PhotoRedactionRefused> { parse() }
            assertEquals(PhotoRedactionRefused.Reason.PLAN_FAILED, refused.reason)
            assertEquals(PhotoRedactionRefused.MESSAGE, refused.message)
            assertTrue(requests.isEmpty())
            assertEquals(0, encodes)
        }

    @Test
    fun `a photo with no text is not sent`() =
        runBlocking<Unit> {
            val refused = assertFailsWith<PhotoRedactionRefused> { service.parse(photo(withText = false)) }
            assertEquals(PhotoRedactionRefused.Reason.NO_TEXT, refused.reason)
            assertTrue(planned.isEmpty())
            assertTrue(requests.isEmpty())
        }

    @Test
    fun `a stale redaction plans again once and repaints, and a second one is a plan failure`() =
        runBlocking<Unit> {
            edgeReplies += response(stale, 409)
            edgeReplies += response(edgeReceipt)
            assertEquals("Tesco", parse().storeName)
            assertEquals(2, planned.size)
            assertEquals(2, requests.size)
            assertEquals(2, encodes)

            requests.clear()
            edgeReplies += response(stale, 409)
            edgeReplies += response(stale, 409)
            assertEquals(PhotoRedactionRefused.Reason.PLAN_FAILED, assertFailsWith<PhotoRedactionRefused> { parse() }.reason)
            assertEquals(2, requests.size)
        }

    @Test
    fun `a refused redaction is the scanner's reason to read on the device`() =
        runBlocking<Unit> {
            planOutcome = { throw IOException("offline") }
            val photo = Photo(tillLines, jpeg)
            val failures = mutableListOf<String>()
            val receipt = ReceiptScanner(service, { now }, { london }).read(photo) { failures += it }
            assertEquals(listOf(PhotoRedactionRefused.MESSAGE), failures)
            assertEquals(1, photo.recognised)
            assertEquals(listOf("MILK"), receipt.items.map { it.name })
            assertTrue(requests.isEmpty())
        }

    @Test
    fun `a photo that can't be encoded is refused before anything is sent`() =
        runBlocking<Unit> {
            // Signed in it has no text to plan from, so the photo stays on the phone.
            assertEquals(PhotoRedactionRefused.Reason.NO_TEXT, assertFailsWith<PhotoRedactionRefused> { service.parse(photo(null)) }.reason)
            // With only a personal key there is no plan, and the encoder's own words say it.
            signIn(null)
            keys.save("sk-ant-personal")
            assertEquals(
                "Could not compress the receipt image for upload.",
                assertFailsWith<ClaudeReceiptError.ImageEncodingFailed> { service.parse(photo(null)) }.message,
            )
            assertTrue(requests.isEmpty())
        }

    // iOS ScanReceiptResponseTests and Round2ShoppingTests

    /** iOS ScanReceiptResponseTests `aPersonalKeyIsUsedOnceTheAllowanceRunsOut`. */
    @Test
    fun `a personal key is used once the allowance runs out`() {
        val limit = ScanLimitError(ScanBalance.of(0), "")
        assertTrue(ClaudeReceiptService.shouldRetryWithPersonalKey(limit))
    }

    /** iOS Round2ShoppingTests `personalKeyRetriesOnlyQuotaAndServerFailures`. */
    @Test
    fun `personal key retries only quota and server failures`() {
        assertTrue(ClaudeReceiptService.shouldRetryWithPersonalKey(SupabaseError.RateLimited("Daily limit")))
        assertTrue(ClaudeReceiptService.shouldRetryWithPersonalKey(SupabaseError.Http(429, "")))
        assertTrue(ClaudeReceiptService.shouldRetryWithPersonalKey(SupabaseError.Http(503, "")))
        assertFalse(ClaudeReceiptService.shouldRetryWithPersonalKey(SupabaseError.Http(401, "")))
        assertFalse(ClaudeReceiptService.shouldRetryWithPersonalKey(SupabaseError.DecodingFailed("bad")))
        assertFalse(ClaudeReceiptService.shouldRetryWithPersonalKey(UnknownHostException("offline")))
    }

    // The allowance

    @Test
    fun `the allowance is only ever the signed-in account's`() =
        runBlocking<Unit> {
            val lease = auth.accountLease
            allowance.record(ScanBalance.of(3), lease)
            assertEquals(3, allowance.current?.remaining)
            assertEquals(3, allowance.balance.first()?.remaining)
            allowance.record(null, lease)
            assertEquals(3, allowance.current?.remaining)
            auth.signOut()
            assertNull(allowance.current)
            assertNull(allowance.balance.first())
            // A reply for the account that has gone isn't recorded for the next one.
            allowance.record(ScanBalance.of(4), lease)
            assertNull(allowance.current)
        }

    @Test
    fun `one balance request at a time, which goes on when its caller stops waiting`() =
        runBlocking<Unit> {
            val release = CompletableDeferred<Unit>()
            var asked = 0
            val held =
                ScanAllowance(
                    auth,
                    {
                        asked++
                        release.await()
                        ScanBalance.of(2)
                    },
                    scope,
                )
            val first = launch { held.refresh() }
            val second = launch { held.refresh() }
            kotlinx.coroutines.yield()
            first.cancel()
            release.complete(Unit)
            second.join()
            assertEquals(1, asked)
            assertEquals(2, held.current?.remaining)
            held.refresh()
            assertEquals(2, asked)
        }

    @Test
    fun `a failed balance request leaves what was known, and signed out nothing is asked`() =
        runBlocking<Unit> {
            balanceReplies += response("""{"message":"boom"}""", 500)
            allowance.record(ScanBalance.of(3), auth.accountLease)
            allowance.refresh()
            assertEquals(3, allowance.current?.remaining)
            signIn(null)
            requests.clear()
            allowance.refresh()
            assertTrue(requests.isEmpty())
        }

    // The scanner's read

    private class Photo(
        private val lines: List<OcrLine>,
        private val jpeg: ByteArray?,
    ) : ReceiptPhoto {
        var recognised = 0

        override suspend fun uploadJpeg(): ByteArray? = jpeg

        override suspend fun redactable(): RedactablePhoto? =
            jpeg?.let {
                object : RedactablePhoto {
                    override val lines: List<String> = listOf("TESCO")

                    override suspend fun paint(plan: RedactPlan): ByteArray = it
                }
            }

        override suspend fun recognisedLines(): List<OcrLine> {
            recognised++
            return lines
        }
    }

    private val tillLines = listOf(OcrLine("TESCO", 1f), OcrLine("MILK 1.45", 0.8f), OcrLine("TOTAL 1.45", 1f))

    @Test
    fun `with AI the device's text isn't read`() =
        runBlocking<Unit> {
            edgeReplies += response(edgeReceipt)
            val photo = Photo(tillLines, jpeg)
            val failures = mutableListOf<String>()
            val receipt = ReceiptScanner(service, { now }, { london }).read(photo) { failures += it }
            assertEquals(2, receipt.items.size)
            assertEquals(0, photo.recognised)
            assertTrue(failures.isEmpty())
        }

    @Test
    fun `a failed AI read says why and the receipt is read on the device`() =
        runBlocking<Unit> {
            edgeReplies += response(limitReply, 402)
            val photo = Photo(tillLines, jpeg)
            val failures = mutableListOf<String>()
            val receipt = ReceiptScanner(service, { now }, { london }).read(photo) { failures += it }
            assertEquals(1, failures.size)
            assertTrue(failures.single().startsWith("You've used your 4 free AI scans this month. Resets "))
            assertEquals(listOf("MILK"), receipt.items.map { it.name })
            assertEquals(listOf(true), receipt.items.map { it.needsReview })
            assertEquals(1, photo.recognised)
        }

    @Test
    fun `signed out with no key the device reads the receipt and nothing is reported`() =
        runBlocking<Unit> {
            signIn(null)
            val scanner = ReceiptScanner(service, { now }, { london })
            assertFalse(scanner.usesAi)
            val failures = mutableListOf<String>()
            val receipt = scanner.read(Photo(tillLines, jpeg)) { failures += it }
            assertEquals("TESCO", receipt.storeName)
            assertTrue(failures.isEmpty())
            assertTrue(requests.isEmpty())
        }

    @Test
    fun `no reply reads as one plain sentence, never the system's text`() {
        assertEquals(ErrorText.CONNECTION, ReceiptScanErrorText.of(UnknownHostException("api.anthropic.com")))
        assertEquals(ErrorText.CONNECTION, ReceiptScanErrorText.of(IOException("reset")))
        assertEquals("Could not read the API response structure.", ReceiptScanErrorText.of(ClaudeReceiptError.ResponseParsingFailed()))
        assertEquals(
            "Too many scan attempts. Try again later.",
            ReceiptScanErrorText.of(SupabaseError.RateLimited("Too many scan attempts. Try again later.")),
        )
    }
}
