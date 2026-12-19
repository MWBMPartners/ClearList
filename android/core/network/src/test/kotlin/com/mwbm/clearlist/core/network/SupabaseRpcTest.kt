package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.PushPlatform
import com.mwbm.clearlist.core.model.RsvpStatus
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlertPrefs
import com.mwbm.clearlist.core.sync.ListAlerts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** RPC and Edge function requests (API_CONTRACT §3), over real HTTP. */
class SupabaseRpcTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(Job())
    private val list: UUID = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000AAAA")
    private val listId = "0e8d2c4a-0000-4000-8000-00000000aaaa"
    private val now = Instant.parse("2026-10-27T12:34:56Z")
    private lateinit var config: SupabaseConfig
    private lateinit var rpc: SupabaseRpc

    @BeforeTest
    fun start() {
        server.start()
        config = SupabaseConfig(server.url("/").toString().trimEnd('/'), "anon-key")
        rpc = rpc(SupabaseSession("access-1", "refresh-1", now.epochSecond + 3600, "user-a"))
    }

    @AfterTest
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun rpc(session: SupabaseSession?): SupabaseRpc {
        val auth = AuthClient(config, OkHttpTransport(), InMemorySessionStore(session), scope, clock = { now })
        return SupabaseRpc(config, auth, SupabaseRest(config, auth, InMemoryInviteTokenStore(), clock = { now }))
    }

    private fun reply(
        body: String = "",
        code: Int = 200,
    ) = server.enqueue(
        MockResponse
            .Builder()
            .code(code)
            .body(body)
            .build(),
    )

    private fun take(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS)!!

    private fun RecordedRequest.json(): JsonElement = Json.parseToJsonElement(body!!.utf8())

    private fun json(text: String) = Json.parseToJsonElement(text)

    private fun RecordedRequest.assertRpc(
        name: String,
        body: String,
    ) {
        assertEquals("POST", method)
        assertEquals("/rest/v1/rpc/$name", target)
        assertEquals("anon-key", headers["apikey"])
        assertEquals("Bearer access-1", headers["Authorization"])
        assertNull(headers["Prefer"])
        assertEquals(json(body), json())
    }

    private fun RecordedRequest.assertFunction(
        name: String,
        body: String,
    ) {
        assertEquals("POST", method)
        assertEquals("/functions/v1/$name", target)
        assertEquals("Bearer access-1", headers["Authorization"])
        assertTrue(headers["Content-Type"]!!.startsWith("application/json"))
        assertNull(headers["apikey"])
        assertEquals(json(body), json())
    }

    @Test
    fun `accepting an invite reads success, already-member and refusals`() =
        runBlocking<Unit> {
            reply(
                """{"success":true,"already_member":false,"role":"editor","list_id":"$listId","list_name":"Party","list_emoji":"🎉",""" +
                    """"list_type":"party","accent_color_hex":"#FF2D55","budget":null,"owner_id":"user-b"}""",
            )
            reply("""{"error":"This invite has expired"}""")
            reply("""{"success":true,"list_id":"not-a-uuid"}""")
            val joined = rpc.acceptInvite("0123456789abcdef0123456789abcdef")
            assertEquals(list, joined.joinedListId)
            assertEquals("Party", joined.listName)
            take().assertRpc("accept_invite", """{"p_token":"0123456789abcdef0123456789abcdef"}""")
            val expired = rpc.acceptInvite("t")
            assertEquals("This invite has expired", expired.error)
            assertNull(expired.joinedListId)
            assertNull(rpc.acceptInvite("t").joinedListId)
        }

    @Test
    fun `push devices register as FCM and unregister by token`() =
        runBlocking<Unit> {
            repeat(3) { reply() }
            rpc.registerPushDevice("fcm:Token_1-abc", "production", PushPlatform.FCM)
            rpc.registerPushDevice("00ab", "sandbox", PushPlatform.APNS)
            rpc.unregisterPushDevice("fcm:Token_1-abc")
            take().assertRpc(
                "clearlist_register_push_device",
                """{"p_token":"fcm:Token_1-abc","p_environment":"production","p_platform":"fcm"}""",
            )
            take().assertRpc("clearlist_register_push_device", """{"p_token":"00ab","p_environment":"sandbox"}""")
            take().assertRpc("clearlist_unregister_push_device", """{"p_token":"fcm:Token_1-abc"}""")
        }

    @Test
    fun `a registration carries the push key, and a server without the key function is asked again without it`() =
        runBlocking<Unit> {
            val key = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="
            reply()
            rpc.registerPushDevice("fcm:Token_1-abc", "production", PushPlatform.FCM, key)
            take().assertRpc(
                "clearlist_register_push_device",
                """{"p_token":"fcm:Token_1-abc","p_environment":"production","p_platform":"fcm","p_key":"$key"}""",
            )
            // A server before the migration: 404 PGRST202, then once more without the key.
            reply("""{"code":"PGRST202","message":"Could not find the function public.clearlist_register_push_device"}""", code = 404)
            reply()
            rpc.registerPushDevice("fcm:Token_1-abc", "production", PushPlatform.FCM, key)
            assertTrue(take().json().toString().contains("p_key"))
            take().assertRpc(
                "clearlist_register_push_device",
                """{"p_token":"fcm:Token_1-abc","p_environment":"production","p_platform":"fcm"}""",
            )
            // Any other refusal is not retried, and the key is not echoed in it.
            reply("""{"code":"22023","message":"Invalid push key"}""", code = 400)
            val refused = assertFailsWith<SupabaseError.Http> { rpc.registerPushDevice("t", "production", PushPlatform.FCM, key) }
            assertEquals("22023", refused.code)
            take()
            assertNull(server.takeRequest(100, TimeUnit.MILLISECONDS))
        }

    @Test
    fun `the live shopping registration sends the FCM token and the lists, and ending it names the kind`() =
        runBlocking<Unit> {
            repeat(2) { reply() }
            val other = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000BBBB")
            rpc.registerLiveActivity("fcm:Token_1-abc", listOf(list, other))
            rpc.endLiveActivity("fcm:Token_1-abc")
            // API_CONTRACT §3.4a: no `p_activity_token` for Android; lowercase list ids.
            take().assertRpc(
                "clearlist_register_live_activity",
                """{"p_device_token":"fcm:Token_1-abc","p_kind":"shopping","p_lists":["$listId","0e8d2c4a-0000-4000-8000-00000000bbbb"]}""",
            )
            take().assertRpc("clearlist_end_live_activity", """{"p_device_token":"fcm:Token_1-abc","p_kind":"shopping"}""")
        }

    @Test
    fun `a server without the live migration fails with PGRST202 for the caller to ignore`() =
        runBlocking<Unit> {
            reply("""{"code":"PGRST202","message":"Could not find the function"}""", code = 404)
            val missing = assertFailsWith<SupabaseError.Http> { rpc.registerLiveActivity("t", listOf(list)) }
            assertEquals(404, missing.status)
            assertEquals("PGRST202", missing.code)
        }

    @Test
    fun `progress asks list-notify for counts with no item ids`() =
        runBlocking<Unit> {
            reply("""{"sent":1}""")
            val response = rpc.notifyList(list, ListAlertKind.PROGRESS, emptyList())
            assertEquals(200, response.status)
            val request = take()
            assertEquals("/functions/v1/list-notify", request.url.encodedPath)
            assertEquals(json("""{"listId":"$listId","kind":"progress"}"""), request.json())
        }

    @Test
    fun `a join code is made for an invite, and the switch being off is told apart from other failures`() =
        runBlocking<Unit> {
            val invite = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000CCCC")
            reply("""{"code":"ABCDE-FGHJK","expiresAt":"2026-12-20T10:15:00Z"}""")
            assertEquals(JoinCode("ABCDE-FGHJK", "2026-12-20T10:15:00Z"), rpc.createJoinCode(invite))
            take().assertRpc("clearlist_create_join_code", """{"p_invite":"0e8d2c4a-0000-4000-8000-00000000cccc"}""")

            // The switch is off (matched on the error's code, whatever the HTTP status), or the migration isn't there.
            reply("""{"code":"0A000","message":"join_codes_off","hint":"join_codes_off"}""", code = 400)
            assertTrue(JoinCodes.isOff(assertFailsWith { rpc.createJoinCode(invite) }))
            reply("""{"code":"PGRST202","message":"Could not find the function"}""", code = 404)
            assertTrue(JoinCodes.isOff(assertFailsWith { rpc.createJoinCode(invite) }))
            // Anything else is not "off".
            reply("""{"code":"23514","message":"invite_unusable"}""", code = 400)
            assertFalse(JoinCodes.isOff(assertFailsWith { rpc.createJoinCode(invite) }))
            reply("""{"code":"42501","message":"forbidden"}""", code = 403)
            assertFalse(JoinCodes.isOff(assertFailsWith { rpc.createJoinCode(invite) }))
        }

    @Test
    fun `alert preferences, mute and RSVPs`() =
        runBlocking<Unit> {
            reply("""{"itemsGiven":true,"itemsCollected":false}""")
            reply("""{"itemsGiven":false,"itemsCollected":false}""")
            reply("true")
            reply("false")
            reply()
            reply()
            assertEquals(ListAlertPrefs(itemsGiven = true, itemsCollected = false), rpc.fetchListAlertPrefs())
            assertEquals(ListAlertPrefs(false, false), rpc.setListAlertPrefs(ListAlertPrefs(false, false)))
            assertTrue(rpc.setListMuted(list, true))
            assertEquals(false, rpc.setListMuted(list, false))
            rpc.setRsvp(list, RsvpStatus.NOT_GOING)
            rpc.setRsvp(list, null)
            take().assertRpc("clearlist_notification_prefs", "{}")
            take().assertRpc("clearlist_set_notification_prefs", """{"p_items_given":false,"p_items_collected":false}""")
            take().assertRpc("clearlist_set_list_muted", """{"p_list":"$listId","p_muted":true}""")
            take()
            take().assertRpc("clearlist_set_rsvp", """{"p_list":"$listId","p_status":"not_going"}""")
            take().assertRpc("clearlist_set_rsvp", """{"p_list":"$listId","p_status":null}""")
        }

    @Test
    fun `RPC refusals carry the server's message`() =
        runBlocking<Unit> {
            reply("""{"code":"42501","message":"Not a member of this list"}""", code = 403)
            val error = assertFailsWith<SupabaseError.Http> { rpc.setRsvp(list, RsvpStatus.GOING) }
            assertEquals(403, error.status)
            assertEquals("Not a member of this list", error.serverMessage)
        }

    @Test
    fun `list-notify gets lowercase ids, only when there are some, and its raw reply comes back`() =
        runBlocking<Unit> {
            val milk = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000CCCC")
            reply("""{"sent":2}""")
            reply("""{"error":"Too soon","retryAfter":42}""", code = 429)
            assertEquals(HttpResponse(200, """{"sent":2}"""), rpc.notifyList(list, ListAlertKind.COLLECTED, emptyList()))
            val tooSoon = rpc.notifyList(list, ListAlertKind.GIVEN, listOf(milk))
            assertEquals(429, tooSoon.status)
            assertEquals(ListAlerts.Outcome.Retry(43), ListAlerts.outcome(tooSoon.status, tooSoon.body))
            take().assertFunction("list-notify", """{"listId":"$listId","kind":"collected"}""")
            take().assertFunction(
                "list-notify",
                """{"listId":"$listId","kind":"given","itemIds":["0e8d2c4a-0000-4000-8000-00000000cccc"]}""",
            )
        }

    /** iOS `SupabaseManager.linkPreview` (ServicesSupabaseManager.swift:808-813): the link and language, and the raw reply back. */
    @Test
    fun `link-preview gets the link and the language, and its raw reply comes back`() =
        runBlocking<Unit> {
            reply("""{"title":"Kettle"}""")
            reply("""{"error":"Too many","code":"rate_limited","retryAfter":120}""", code = 429)
            val kettle = "https://example.com/kettle"
            val found = rpc.linkPreview(kettle, "en-GB")
            assertEquals(HttpResponse(200, """{"title":"Kettle"}"""), found)
            assertEquals(LinkPreviewOutcome.Preview(LinkPreview("Kettle")), LinkPreviewReply.outcome(found))
            assertEquals(LinkPreviewOutcome.RetryAfter(120.0), LinkPreviewReply.outcome(rpc.linkPreview(kettle, "fr-FR")))
            take().assertFunction("link-preview", """{"url":"$kettle","language":"en-GB"}""")
            take().assertFunction("link-preview", """{"url":"$kettle","language":"fr-FR"}""")
            assertEquals(12, SupabaseRpc.LINK_PREVIEW_TIMEOUT.inWholeSeconds)
        }

    /**
     * The M4 functions (design §5): `places` (Android's place search; iPhone uses MapKit) and `weather` (iOS
     * `SupabaseManager.weather`, ServicesSupabaseManager.swift:852-857), each with its body and the raw reply back.
     */
    @Test
    fun `places and weather get their bodies, and their raw replies come back`() =
        runBlocking<Unit> {
            reply("""{"results":[]}""")
            reply("""{"error":"Weather isn't available yet.","code":"weather_unconfigured","retryAfter":21600}""", code = 503)
            val search = rpc.places(PlacesReply.autocompleteBody("sagrada fam", "en-GB"))
            assertEquals(PlacesOutcome.Suggestions(emptyList()), PlacesReply.suggestions(search))
            val body = buildJsonObject { put("op", "days") }
            assertEquals(WeatherOutcome.Unavailable(21_600.0), WeatherReply.days(rpc.weather(body)))
            take().assertFunction("places", """{"op":"autocomplete","q":"sagrada fam","lang":"en-GB"}""")
            take().assertFunction("weather", """{"op":"days"}""")
            assertEquals(12, SupabaseRpc.PLACES_TIMEOUT.inWholeSeconds)
            assertEquals(15, SupabaseRpc.WEATHER_TIMEOUT.inWholeSeconds)
        }

    @Test
    fun `the alerts host connects ListAlerts to list-notify`() =
        runBlocking<Unit> {
            val session = SupabaseSession("access-1", "r", now.epochSecond + 3600, "user-a")
            val auth = AuthClient(config, OkHttpTransport(), InMemorySessionStore(session), scope, clock = { now })
            val rpc = SupabaseRpc(config, auth, SupabaseRest(config, auth, InMemoryInviteTokenStore(), clock = { now }))
            val alerts = ListAlerts(InMemoryPreferenceStore(), SupabaseListAlertsHost(auth, rpc) { false }, scope)
            reply("""{"sent":3}""")
            reply("""{"error":"Push notifications aren't set up yet","code":"push_unconfigured"}""", code = 503)
            assertEquals(ListAlerts.Outcome.Done, alerts.tellShopping(list))
            assertEquals(ListAlerts.Outcome.Drop, alerts.tellShopping(list))
            take().assertFunction("list-notify", """{"listId":"$listId","kind":"shopping"}""")
        }

    @Test
    fun `receipts go to parse-receipt and the allowance comes back`() =
        runBlocking<Unit> {
            reply(
                """{"receipt":{"storeName":"Tesco","total":1.5,"items":[{"name":"Milk","normalizedName":"milk","quantity":1,""" +
                    """"unitPrice":1.5,"totalPrice":1.5,"confidence":0.9}]},"freeScansRemaining":3,"freeScansPerMonth":4,""" +
                    """"resetsAt":"2026-11-01T00:00:00Z"}""",
            )
            reply("""{"error":"You've used your 4 free AI scans this month.","code":"scan_limit","freeScansRemaining":0}""", code = 402)
            val response = rpc.parseReceipt("/9j/AAAA")
            assertEquals(
                "Milk",
                response.receipt.items
                    .single()
                    .name,
            )
            assertEquals(ScanBalance(3, 4, Instant.parse("2026-11-01T00:00:00Z")), response.balance)
            take().assertFunction("parse-receipt", """{"imageBase64":"/9j/AAAA","mimeType":"image/jpeg"}""")
            assertFailsWith<ScanLimitError> { rpc.parseReceipt("/9j/AAAA") }
        }

    @Test
    fun `the redaction plan is asked for the lines and read, and a scan carries the text and digest (DV-02)`() =
        runBlocking<Unit> {
            reply(
                """{"version":1,"spans":[{"line":1,"start":0,"end":6,"kind":"ref","label":"⟦REF_1⟧","draw":"label"}],""" +
                    """"digest":"6cb1debfc6f8dbac120e4dd5e394fc41","extra":true}""",
            )
            val plan = rpc.redactPlan(listOf("BOOKING REF", "K8DPQ2"))
            assertEquals(RedactPlan(1, listOf(RedactSpan(1, 0, 6, "ref", "⟦REF_1⟧", "label")), "6cb1debfc6f8dbac120e4dd5e394fc41"), plan)
            take().assertFunction("parse-receipt", """{"mode":"redact-plan","version":1,"lines":["BOOKING REF","K8DPQ2"]}""")
            assertEquals(15, SupabaseRpc.REDACT_PLAN_TIMEOUT.inWholeSeconds)

            // Any failure is thrown, so the photo isn't sent: an older server's 422, a 429, garbage.
            reply("""{"error":"Unsupported mode"}""", code = 422)
            assertEquals(422, assertFailsWith<SupabaseError.Http> { rpc.redactPlan(listOf("x")) }.status)
            reply("""{"error":"Too many redaction requests.","code":"rate_limited","retryAfter":5}""", code = 429)
            assertEquals(429, assertFailsWith<SupabaseError.Http> { rpc.redactPlan(listOf("x")) }.status)
            reply("not json")
            assertFailsWith<SupabaseError.DecodingFailed> { rpc.redactPlan(listOf("x")) }
            repeat(3) { take() }

            val attachment = RedactionAttachment("TESCO\nTOTAL 1.00", "0758d3e6bad84d88a95f4c36403d7d44")
            val stale = """{"error":"The photo's redaction is out of date. Please try again.","code":"REDACTION_STALE"}"""
            reply(stale, code = 409)
            assertFailsWith<RedactionStaleError> { rpc.parseReceipt("/9j/AAAA", redaction = attachment) }
            reply(stale, code = 409)
            assertFailsWith<RedactionStaleError> { rpc.parseBill("/9j/AAAA", "GBP", attachment) }
            take().assertFunction(
                "parse-receipt",
                """{"imageBase64":"/9j/AAAA","mimeType":"image/jpeg","ocrText":"TESCO\nTOTAL 1.00",""" +
                    """"redaction":{"version":1,"digest":"0758d3e6bad84d88a95f4c36403d7d44"}}""",
            )
            take().assertFunction(
                "parse-receipt",
                """{"mode":"bill","imageBase64":"/9j/AAAA","currencyHint":"GBP","ocrText":"TESCO\nTOTAL 1.00",""" +
                    """"redaction":{"version":1,"digest":"0758d3e6bad84d88a95f4c36403d7d44"}}""",
            )
            // Any other 409 stays an HTTP error.
            reply("""{"error":"conflict"}""", code = 409)
            assertFalse(assertFailsWith<SupabaseError.Http> { rpc.parseReceipt("/9j/AAAA") } is RedactionStaleError)
            take()
        }

    @Test
    fun `the scan balance RPC sends an empty object`() =
        runBlocking<Unit> {
            reply("""[{"freeScansRemaining":2}]""")
            assertEquals(ScanBalance(2, 4, null), rpc.fetchScanBalance())
            take().assertRpc("clearlist_scan_balance", "{}")
        }

    @Test
    fun `recipes read with the session, or the anon key when signed out`() =
        runBlocking<Unit> {
            val recipe =
                """[{"id":"r1","title":"Pancakes","servings":4,"share_code":"AB12+CD3","author_id":"u","save_count":0,"import_count":2}]"""
            reply(recipe)
            reply(
                """[{"id":"i1","name":"Flour","normalized_name":"flour","grocery_category":"bakery","is_optional":false,"sort_order":0}]""",
            )
            reply(recipe)
            assertEquals("Pancakes", rpc.fetchRecipe("AB12+CD3").title)
            assertEquals("flour", rpc.fetchIngredients("r1").single().normalizedName)
            rpc(null).fetchRecipe("AB12+CD3")
            take().apply {
                assertEquals("GET", method)
                assertEquals("/rest/v1/recipes?share_code=eq.AB12%2BCD3&select=*", target)
                assertEquals("anon-key", headers["apikey"])
                assertEquals("application/json", headers["Accept"])
                assertEquals("Bearer access-1", headers["Authorization"])
            }
            assertEquals("/rest/v1/recipe_ingredients?recipe_id=eq.r1&order=sort_order.asc&select=*", take().target)
            assertEquals("Bearer anon-key", take().headers["Authorization"])
        }

    @Test
    fun `a missing recipe and a failed read are errors`() =
        runBlocking<Unit> {
            reply("[]")
            reply(code = 500)
            assertEquals(404, assertFailsWith<SupabaseError.Http> { rpc.fetchRecipe("ZZZZ9999") }.status)
            val failed = assertFailsWith<SupabaseError.Http> { rpc.fetchRecipe("ZZZZ9999") }
            assertEquals("Recipe fetch failed", failed.serverMessage)
            assertFailsWith<SupabaseError.InvalidUrl> { rpc.fetchRecipe("") }
        }
}
