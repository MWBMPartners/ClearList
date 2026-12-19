package com.mwbm.clearlist.wear

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.wear.InMemoryBlobStore
import com.mwbm.clearlist.core.wear.WatchOutbox
import com.mwbm.clearlist.core.wear.WatchReviewAction
import com.mwbm.clearlist.core.wear.WatchSession
import com.mwbm.clearlist.core.wear.WatchSnapshotCache
import com.mwbm.clearlist.wear.standalone.GoogleIdTokenSource
import com.mwbm.clearlist.wear.standalone.HttpRequest
import com.mwbm.clearlist.wear.standalone.HttpResponse
import com.mwbm.clearlist.wear.standalone.HttpTransport
import com.mwbm.clearlist.wear.standalone.JoinCodes
import com.mwbm.clearlist.wear.standalone.JoinReply
import com.mwbm.clearlist.wear.standalone.KeystoreSessionVault
import com.mwbm.clearlist.wear.standalone.SecretBox
import com.mwbm.clearlist.wear.standalone.SessionVault
import com.mwbm.clearlist.wear.standalone.StandaloneWatchPhone
import com.mwbm.clearlist.wear.standalone.TickReply
import com.mwbm.clearlist.wear.standalone.WatchMode
import com.mwbm.clearlist.wear.standalone.WatchModes
import com.mwbm.clearlist.wear.standalone.WearAuth
import com.mwbm.clearlist.wear.standalone.WearAuthError
import com.mwbm.clearlist.wear.standalone.WearStandaloneClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.IOException
import java.time.Instant
import java.util.UUID

/**
 * The standalone watch (docs/widgets/DESIGN.md W42, §8.6), built and switched OFF: sign-in (API_CONTRACT §1.7), the session and its refresh
 * (§1.2), the pull and the writes (§5.3, §5.2, §3.39), join codes (§3.44, with the refusal when the server's switch is off) and the
 * session and outbox running against a fake server. No test reaches a real one.
 */
@RunWith(AndroidJUnit4::class)
class StandaloneTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val me = "aaaaaaaa-0000-4000-8000-000000000001"
    private var now = Instant.parse("2026-12-19T10:00:00Z")

    /** A server that answers by method and path prefix, and remembers what it was asked. */
    private class Server : HttpTransport {
        val requests = java.util.concurrent.CopyOnWriteArrayList<HttpRequest>()
        val routes = mutableListOf<Pair<(HttpRequest) -> Boolean, (HttpRequest) -> HttpResponse>>()
        var failNext = 0

        fun on(
            method: String,
            contains: String,
            answer: (HttpRequest) -> HttpResponse,
        ) {
            routes += ({ r: HttpRequest -> r.method == method && r.url.contains(contains) } to answer)
        }

        fun reply(
            method: String,
            contains: String,
            status: Int,
            body: String,
        ) = on(method, contains) { HttpResponse(status, body) }

        override suspend fun send(request: HttpRequest): HttpResponse {
            requests += request
            if (failNext > 0) {
                failNext--
                throw IOException("offline")
            }
            return routes.lastOrNull { it.first(request) }?.second?.invoke(request) ?: HttpResponse(404, """{"message":"no route"}""")
        }

        fun to(contains: String) = requests.filter { it.url.contains(contains) }
    }

    private class XorBox : SecretBox {
        override fun seal(plain: ByteArray) = plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()

        override fun open(sealed: ByteArray) = sealed.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
    }

    private val server = Server()
    private val google = GoogleIdTokenSource { nonce -> "google-token-for-$nonce" }
    private val vaultFile get() = java.io.File(folder.root, "watch/session.bin")
    private val vault: SessionVault by lazy { KeystoreSessionVault(vaultFile, XorBox()) }

    private fun auth() = WearAuth(vault, server, google, { now })

    private fun tokenReply(
        access: String = "access-1",
        refresh: String = "refresh-1",
        expires: Int = 3600,
    ) = """{"access_token":"$access","refresh_token":"$refresh","expires_in":$expires,"user":{"id":"$me"}}"""

    private fun signedIn(): WearAuth =
        auth().also {
            server.reply("POST", "grant_type=id_token", 200, tokenReply())
            runBlocking { it.signIn() }
        }

    // --- sign-in and the session -----------------------------------------------------------------------------------------

    @Test
    fun `sign in hands Google the hash of a nonce, sends the raw nonce, and keeps the session sealed in a file`() {
        val auth = signedIn()
        val request = server.to("grant_type=id_token").single()
        assertEquals("POST", request.method)
        assertEquals(
            WearAuth.sha256Hex(Regex("\"nonce\":\"([0-9a-f]{64})\"").find(request.text)!!.groupValues[1]),
            request.text.substringAfter("google-token-for-").substringBefore('"'),
        )
        assertTrue(request.text.contains("\"provider\":\"google\""))
        assertTrue(request.headers["apikey"]!!.startsWith("eyJ"))
        assertTrue(auth.isSignedIn)
        assertEquals(me, auth.userId)
        // The file holds no readable token, and a new process reads it back.
        assertFalse(vaultFile.readText().contains("access-1"))
        assertEquals("access-1", WearAuth(vault, server, google, { now }).let { runBlocking { it.accessToken() } })
    }

    @Test
    fun `a refused exchange is no session`() {
        server.reply("POST", "grant_type=id_token", 400, """{"message":"bad nonce"}""")
        val auth = auth()
        try {
            runBlocking { auth.signIn() }
            throw AssertionError("signed in")
        } catch (e: WearAuthError.Refused) {
            assertEquals(400, e.status)
        }
        assertFalse(auth.isSignedIn)
    }

    @Test
    fun `the token is refreshed when it ends within 60 s, once for concurrent callers, and the rotated token is kept`() {
        val auth = signedIn()
        server.on("POST", "grant_type=refresh_token") { HttpResponse(200, tokenReply("access-2", "refresh-2")) }
        // Fresh: no refresh.
        assertEquals("access-1", runBlocking { auth.accessToken() })
        assertTrue(server.to("refresh_token").isEmpty())
        now = now.plusSeconds(3_560)
        val tokens = runBlocking { (1..4).map { async(Dispatchers.Default) { auth.accessToken() } }.awaitAll() }
        assertEquals(setOf("access-2"), tokens.toSet())
        assertEquals(1, server.to("refresh_token").size)
        assertTrue(
            server
                .to("refresh_token")
                .single()
                .text
                .contains("refresh-1"),
        )
        assertEquals("refresh-2", vault.read()!!.refreshToken)
    }

    @Test
    fun `a refresh that gets no answer is tried once more at once`() {
        val auth = signedIn()
        now = now.plusSeconds(3_599)
        server.on("POST", "grant_type=refresh_token") { HttpResponse(200, tokenReply("access-2", "refresh-2")) }
        server.failNext = 1
        assertEquals("access-2", runBlocking { auth.accessToken() })
        assertEquals(2, server.to("refresh_token").size)
    }

    @Test
    fun `a revoked refresh token signs out and forgets the session`() {
        val auth = signedIn()
        now = now.plusSeconds(3_599)
        server.reply("POST", "grant_type=refresh_token", 400, """{"error":"invalid_grant"}""")
        try {
            runBlocking { auth.accessToken() }
            throw AssertionError("still signed in")
        } catch (_: WearAuthError.SignedOut) {
        }
        assertFalse(auth.isSignedIn)
        assertFalse(vaultFile.exists())
    }

    @Test
    fun `sign out forgets the session, and a damaged file is no session`() {
        val auth = signedIn()
        auth.signOut()
        assertNull(vault.read())
        vaultFile.parentFile!!.mkdirs()
        vaultFile.writeBytes(byteArrayOf(1, 2, 3))
        assertNull(vault.read())
        assertFalse(WearAuth(vault, server, google, { now }).isSignedIn)
    }

    // --- the pull -----------------------------------------------------------------------------------------------------------

    private fun serveAccount() {
        server.reply(
            "GET",
            "grocery_lists?",
            200,
            """[{"id":"11111111-0000-4000-8000-000000000001","user_id":"$me","name":"Groceries","emoji":"🛒","list_type":"grocery","accent_color_hex":"#34C759","is_pinned":true,"deleted_at":null},
               {"id":"22222222-0000-4000-8000-000000000002","user_id":"bbbbbbbb-0000-4000-8000-000000000009","name":"Chores","emoji":"🧹","list_type":"todo","accent_color_hex":"#FF9500","is_pinned":false,"deleted_at":null,"rule_tick_approval":true}]""",
        )
        server.reply(
            "GET",
            "list_items?list_id=eq.11111111",
            200,
            """[{"id":"a1","user_id":"$me","name":"Milk","emoji":"🥛","quantity":2,"unit":"L","category":"dairy","is_checked":false,"sort_order":1,"deleted_at":null}]""",
        )
        server.reply(
            "GET",
            "list_items?list_id=eq.22222222",
            200,
            """[{"id":"c1","user_id":"bbbbbbbb-0000-4000-8000-000000000009","name":"Tidy","emoji":"","quantity":1,"unit":"each","category":"other","is_checked":false,"sort_order":1,"deleted_at":null,"assignee_id":"$me","assignee_name":"You"}]""",
        )
        server.on("POST", "rpc/clearlist_list_members") { r ->
            if (r.text.contains("11111111")) {
                HttpResponse(403, """{"code":"42501","message":"Not a member of this list","hint":"forbidden"}""")
            } else {
                HttpResponse(
                    200,
                    """{"listId":"22222222-0000-4000-8000-000000000002","myRole":"editor","members":[{"userId":"bbbbbbbb-0000-4000-8000-000000000009","role":"owner","isAdmin":false},{"userId":"$me","role":"editor","isAdmin":false}]}""",
                )
            }
        }
    }

    @Test
    fun `the pull reads the account's lists, their items and members with its own session and builds v2 with the rules`() {
        val auth = signedIn()
        serveAccount()
        val pull = runBlocking { WearStandaloneClient(auth, server, { now }).pull() }
        assertEquals(me, pull.accountScope)
        assertEquals("11111111-0000-4000-8000-000000000001", pull.groceryListId)
        assertEquals(listOf("Groceries", "Chores"), pull.lists.map { it.name })
        val chores = pull.lists[1]
        assertEquals(true, chores.needsApproval)
        assertEquals("pending", chores.items.single().tick)
        assertEquals(false, chores.canAdd == true && chores.isAdmin == true)
        // Every call carries the §0.1 headers: the anon key and the session's bearer token.
        val calls = server.requests.filter { it.url.contains("/rest/v1/") }
        assertTrue(
            calls.all {
                it.headers["Authorization"] == "Bearer access-1" &&
                    it.headers["apikey"]!!.startsWith("eyJ") &&
                    it.headers["Content-Type"] == "application/json"
            },
        )
        assertTrue(server.to("grocery_lists?select=*&deleted_at=is.null").isNotEmpty())
    }

    // --- the writes -------------------------------------------------------------------------------------------------------------

    @Test
    fun `a tick is the check group, asked back for the stored state`() {
        val auth = signedIn()
        server.reply("GET", "clearlist_profiles", 200, """[{"display_name":"Alex"}]""")
        server.reply(
            "PATCH",
            "list_items?id=eq.a1",
            200,
            """[{"id":"a1","is_checked":true,"tick_pending_by":null,"crossed_out_at":null}]""",
        )
        server.reply("POST", "list-notify", 200, """{"sent":1}""")
        val client = WearStandaloneClient(auth, server, { now })
        assertEquals(TickReply.TICKED, runBlocking { client.tick("11111111-0000-4000-8000-000000000001", "A1", true, now) })
        val patch = server.to("list_items?id=eq.a1").single()
        assertEquals("PATCH", patch.method)
        assertTrue(patch.url.contains("&deleted_at=is.null&select=id,is_checked,tick_pending_by,crossed_out_at"))
        assertEquals("return=representation", patch.headers["Prefer"])
        assertTrue(
            patch.text.contains("\"is_checked\":true") &&
                patch.text.contains("\"checked_by\":\"Alex\"") &&
                patch.text.contains("\"checked_at\":\"2026-12-19T10:00:00Z\""),
        )
        // The others are told, without an apikey header (an Edge function, §0.2).
        val notify = server.to("/functions/v1/list-notify").single()
        assertFalse(notify.headers.containsKey("apikey"))
        assertTrue(notify.text.contains("\"kind\":\"collected\""))
    }

    @Test
    fun `an untick sends the check group's nulls, and the server's reply says pending, refused or gone`() {
        val auth = signedIn()
        val client = WearStandaloneClient(auth, server, { now })
        server.reply("PATCH", "list_items?id=eq.a1", 200, """[{"id":"a1","is_checked":false,"tick_pending_by":null}]""")
        assertEquals(TickReply.TICKED, runBlocking { client.tick("l", "a1", false) })
        assertTrue(
            server
                .to("list_items?id=eq.a1")
                .last()
                .text
                .contains("\"checked_by\":null"),
        )
        server.reply("PATCH", "list_items?id=eq.a2", 200, """[{"id":"a2","is_checked":false,"tick_pending_by":"$me"}]""")
        assertEquals(TickReply.PENDING, runBlocking { client.tick("l", "a2", true) })
        server.reply("PATCH", "list_items?id=eq.a3", 200, """[{"id":"a3","is_checked":false,"tick_pending_by":null}]""")
        assertEquals(TickReply.REFUSED, runBlocking { client.tick("l", "a3", true) })
        server.reply("PATCH", "list_items?id=eq.a4", 200, "[]")
        assertEquals(TickReply.GONE, runBlocking { client.tick("l", "a4", true) })
    }

    @Test
    fun `an add is a minimal insert for each name, after the last item`() {
        val auth = signedIn()
        server.reply("POST", "/rest/v1/list_items", 201, "")
        val ids = ArrayDeque(listOf(UUID(0, 1), UUID(0, 2)))
        runBlocking { WearStandaloneClient(auth, server, { now }, { ids.removeFirst() }).add("L1", "milk and eggs", 7) }
        val post = server.to("/rest/v1/list_items").single()
        assertEquals("resolution=merge-duplicates,return=minimal", post.headers["Prefer"])
        assertTrue(post.text.contains("\"name\":\"milk\"") && post.text.contains("\"name\":\"eggs\""))
        assertTrue(post.text.contains("\"sort_order\":7") && post.text.contains("\"sort_order\":8"))
        assertTrue(post.text.contains("\"user_id\":\"$me\"") && post.text.contains("\"list_id\":\"l1\""))
    }

    @Test
    fun `a review calls clearlist_review_ticks, and a refusal carries the server's words`() {
        val auth = signedIn()
        server.reply("POST", "rpc/clearlist_review_ticks", 200, """{"confirmed":["x"]}""")
        val client = WearStandaloneClient(auth, server, { now })
        runBlocking { client.review("L1", listOf("X", "Y"), WatchReviewAction.REJECT) }
        val body = server.to("rpc/clearlist_review_ticks").single().text
        assertTrue(body.contains("\"p_action\":\"reject\"") && body.contains("\"p_list\":\"l1\"") && body.contains("[\"x\",\"y\"]"))
        server.reply(
            "POST",
            "rpc/clearlist_review_ticks",
            403,
            """{"code":"42501","message":"Only admins can review ticks","hint":"not_admin"}""",
        )
        try {
            runBlocking { client.review("L1", listOf("x"), WatchReviewAction.CONFIRM) }
            throw AssertionError("accepted")
        } catch (e: com.mwbm.clearlist.wear.standalone.WearRefused) {
            assertEquals("Only admins can review ticks", e.message)
        }
    }

    // --- join with a code ------------------------------------------------------------------------------------------------------

    @Test
    fun `join codes read the server's replies, and the switch being off is a refusal that stores nothing`() {
        val auth = signedIn()
        val client = WearStandaloneClient(auth, server, { now })

        fun redeem(
            status: Int,
            body: String,
        ): JoinReply {
            server.reply("POST", "rpc/clearlist_redeem_join_code", status, body)
            return runBlocking { client.redeem("abcde-fghjk") }
        }
        assertEquals(
            JoinReply.Joined("l9"),
            redeem(200, """{"success":true,"already_member":false,"role":"editor","list_id":"L9","list_name":"Trip"}"""),
        )
        assertTrue(
            server
                .to("rpc/clearlist_redeem_join_code")
                .last()
                .text
                .contains("\"p_code\":\"abcde-fghjk\""),
        )
        assertEquals(JoinReply.Invalid, redeem(200, """{"error":"This code is not valid","code":"invalid_code"}"""))
        assertEquals(JoinReply.Invalid, redeem(400, """{"code":"22023","message":"invalid_code","hint":"invalid_code"}"""))
        assertEquals(JoinReply.RateLimited, redeem(403, """{"code":"42501","message":"rate_limited","hint":"rate_limited"}"""))
        assertEquals(JoinReply.Off, redeem(400, """{"code":"0A000","message":"join_codes_off","hint":"join_codes_off"}"""))
        assertEquals(JoinReply.Off, redeem(404, """{"code":"PGRST202","message":"Could not find the function"}"""))
        assertEquals(JoinReply.Refused("This invite has been revoked"), redeem(200, """{"error":"This invite has been revoked"}"""))
    }

    @Test
    fun `codes are normalised as the server does and shown as two groups of five`() {
        assertEquals("ABCDE0FGH1", JoinCodes.normalise(" abcde-oFGH i "))
        assertTrue(JoinCodes.isWellFormed("abcde-fghjk"))
        assertFalse(JoinCodes.isWellFormed("abcde-fghj"))
        assertFalse(JoinCodes.isWellFormed("abcde-fghju"))
        assertEquals("ABCDE-FGHJK", JoinCodes.display("abcdefghjk"))
    }

    // --- the watch's session against the server --------------------------------------------------------------------------------

    @Test
    fun `the session pulls, ticks through the server, and takes the server's word`() =
        runBlocking {
            val auth = signedIn()
            serveAccount()
            server.reply("GET", "clearlist_profiles", 200, "[]")
            server.reply("PATCH", "list_items?id=eq.a1", 200, """[{"id":"a1","is_checked":true,"tick_pending_by":null}]""")
            server.reply("POST", "list-notify", 200, "{}")
            val client = WearStandaloneClient(auth, server, { now })
            val scope = CoroutineScope(Dispatchers.Default)
            val phone = StandaloneWatchPhone(auth, client, online = { true }, scope = scope, clock = { now })
            val outbox = WatchOutbox(InMemoryBlobStore())
            val session = WatchSession(outbox, WatchSnapshotCache(InMemoryBlobStore(), outbox), phone) { now }
            phone.attach(session)
            session.load()
            session.activate(true, null)
            phone.refresh()
            assertEquals(
                listOf("Groceries", "Chores"),
                session.state.value.lists
                    .map { it.name },
            )
            assertEquals("11111111-0000-4000-8000-000000000001", session.state.value.groceryListId)
            assertEquals(AppStyle.NATIVE, session.state.value.style)
            assertEquals(RULES_OK, session.state.value.chores.pane.name)

            session.toggleItem("11111111-0000-4000-8000-000000000001", "a1", currentlyChecked = false)
            // The write runs on its own thread: wait for it and for its answer.
            eventually {
                server.to("list_items?id=eq.a1").isNotEmpty() &&
                    session.state.value.queued == 0 &&
                    server.to("grocery_lists?").size >= 2
            }
            assertEquals(1, server.to("list_items?id=eq.a1").size)
            assertNull(session.state.value.syncError)
        }

    @Test
    fun `a tick the rules refuse leaves the queue with the reason and the row comes back`() =
        runBlocking {
            val auth = signedIn()
            serveAccount()
            server.reply("GET", "clearlist_profiles", 200, "[]")
            server.reply("PATCH", "list_items?id=eq.a1", 200, """[{"id":"a1","is_checked":false,"tick_pending_by":null}]""")
            val phone =
                StandaloneWatchPhone(
                    auth,
                    WearStandaloneClient(auth, server, { now }),
                    { true },
                    CoroutineScope(Dispatchers.Default),
                    { now },
                )
            val outbox = WatchOutbox(InMemoryBlobStore())
            val session = WatchSession(outbox, WatchSnapshotCache(InMemoryBlobStore(), outbox), phone) { now }
            phone.attach(session)
            session.load()
            session.activate(true, null)
            phone.refresh()
            session.toggleItem("11111111-0000-4000-8000-000000000001", "a1", currentlyChecked = false)
            eventually { session.state.value.syncError != null && session.state.value.queued == 0 }
            assertEquals(StandaloneWatchPhone.CANT_TICK, session.state.value.syncError)
            assertEquals(0, session.state.value.queued)
            assertEquals(
                false,
                session.state.value.lists
                    .first()
                    .items
                    .single()
                    .isChecked,
            )
        }

    @Test
    fun `out of reach nothing is sent and the outbox waits`() =
        runBlocking {
            val auth = signedIn()
            serveAccount()
            val phone =
                StandaloneWatchPhone(
                    auth,
                    WearStandaloneClient(auth, server, { now }),
                    { false },
                    CoroutineScope(Dispatchers.Default),
                    { now },
                )
            val outbox = WatchOutbox(InMemoryBlobStore())
            val session = WatchSession(outbox, WatchSnapshotCache(InMemoryBlobStore(), outbox), phone) { now }
            phone.attach(session)
            session.load()
            session.activate(true, null)
            assertFalse(phone.isReachable())
            phone.refresh()
            session.addItem("11111111-0000-4000-8000-000000000001", "bread")
            assertEquals(1, session.state.value.queued)
            assertTrue(server.requests.none { it.method == "POST" && it.url.contains("/rest/v1/list_items") })
        }

    // --- the switch ------------------------------------------------------------------------------------------------------------

    @Test
    fun `the mode is standalone only with the switch on, no phone and the person's choice`() {
        for (switch in listOf(true, false)) {
            for (phone in listOf(true, false)) {
                for (chose in listOf(true, false)) {
                    val expected = if (switch && !phone && chose) WatchMode.STANDALONE else WatchMode.PAIRED
                    assertEquals("$switch $phone $chose", expected, WatchModes.resolve(switch, phone, chose))
                }
            }
        }
    }

    @Test
    fun `the build's switch is off, and the manifest says the app is not standalone`() {
        assertFalse(BuildConfig.WATCH_STANDALONE)
        val app =
            androidx.test.core.app.ApplicationProvider
                .getApplicationContext<ClearlistWatchApp>()
        val meta = app.packageManager.getApplicationInfo(app.packageName, android.content.pm.PackageManager.GET_META_DATA).metaData
        assertNotNull(meta)
        assertEquals(BuildConfig.WATCH_STANDALONE, meta.getBoolean("com.google.android.wearable.standalone", true))
        // With the switch off no runtime is made, and a watch with no phone is as it always was.
        assertNull(app.standalone)
    }

    private val HttpRequest.text: String get() = body.orEmpty()

    private suspend fun eventually(check: () -> Boolean) {
        repeat(500) {
            if (check()) return
            delay(10)
        }
        throw AssertionError("timed out")
    }

    private companion object {
        const val RULES_OK = "MINE"
    }
}
