package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.model.ListRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.net.URLDecoder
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

/**
 * The group, rules, review and history RPCs and the new `select`s (docs/groups/DESIGN.md §3.1 13, §3.2 10, §4 §3.36-§3.42, §5.3,
 * §5.7, §5.23), over real HTTP: lowercase ids, exactly the contract's parameters, every refusal's reason, and a removal or tick
 * reply read from what the server stored.
 */
class GroupsWireTests {
    private val server = MockWebServer()
    private val scope = CoroutineScope(Job())
    private val now = Instant.parse("2026-12-18T12:00:00Z")
    private lateinit var rest: SupabaseRest
    private lateinit var client: GroupsClient
    private val group = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000AAAA")
    private val list = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000BBBB")
    private val item = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000CCCC")

    @BeforeTest
    fun start() {
        server.start()
        val config = SupabaseConfig(server.url("/").toString().trimEnd('/'), "anon-key")
        val session = SupabaseSession("access-1", "refresh-1", now.epochSecond + 3600, "USER-A")
        val auth = AuthClient(config, OkHttpTransport(), InMemorySessionStore(session), scope, clock = { now })
        rest = SupabaseRest(config, auth, InMemoryInviteTokenStore(), clock = { now })
        client = GroupsClient(rest)
    }

    @AfterTest
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun reply(
        body: String,
        code: Int = 200,
    ) = server.enqueue(
        MockResponse
            .Builder()
            .code(code)
            .body(body)
            .build(),
    )

    private fun take(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS)!!

    private fun json(text: String) = Json.parseToJsonElement(text)

    @Test
    fun theRequestsCarryExactlyTheContractsParameters() {
        val g = group.toString().lowercase()
        val l = list.toString().lowercase()
        val i = item.toString().lowercase()
        runBlocking {
            reply("""{"groupId":"$g","listId":"$l","ownerId":"$g","moved":true}""")
            reply("""{"groupId":null,"listId":"$l","ownerId":"$g","moved":true}""")
            reply(rulesReply())
            reply(rulesReply())
            reply("""{"listId":"$l","confirmed":["$i"],"rejected":[],"withdrawn":[],"skipped":[]}""")
            reply("""{"listId":"$l","entries":[],"cursor":null,"canEmpty":true}""")
            reply("""{"listId":"$l","restored":["$i"],"skipped":[]}""")
            reply("""{"listId":"$l","purged":3}""")
            client.addList(group, list)
            client.removeList(list)
            client.setRules(list, ListRules.CHORES)
            client.followGroup(list)
            client.review(list, listOf(item), ReviewAction.CONFIRM)
            client.history(list)
            client.restore(list, listOf(item))
            assertEquals(3, client.emptyHistory(list))
        }
        val expected =
            listOf(
                GroupsWire.ADD_LIST_PATH to """{"p_group":"$g","p_list":"$l"}""",
                GroupsWire.REMOVE_LIST_PATH to """{"p_list":"$l"}""",
                GroupsWire.SET_RULES_PATH to
                    """{"p_list":"$l","p_rules":{"membersAdd":true,"membersTick":true,"tickApproval":true,"membersClear":false,"membersDeleteOwn":false}}""",
                GroupsWire.SET_RULES_PATH to """{"p_list":"$l","p_follow_group":true}""",
                GroupsWire.REVIEW_PATH to """{"p_list":"$l","p_items":["$i"],"p_action":"confirm"}""",
                GroupsWire.HISTORY_PATH to """{"p_list":"$l","p_before":null,"p_limit":100}""",
                GroupsWire.RESTORE_PATH to """{"p_list":"$l","p_items":["$i"]}""",
                GroupsWire.EMPTY_PATH to """{"p_list":"$l"}""",
            )
        for ((path, body) in expected) {
            val sent = take()
            assertEquals("POST", sent.method)
            assertEquals(path, sent.url.encodedPath)
            assertEquals(json(body), json(sent.body!!.utf8()))
        }
    }

    private fun rulesReply(): String =
        """{"listId":"${list.toString().lowercase()}","rules":{"membersAdd":true,"membersTick":true,"tickApproval":true,
        "membersClear":false,"membersDeleteOwn":false},"followGroup":false,"inGroup":true,"groupId":"${group.toString().lowercase()}",
        "rev":3,"preset":"chores"}"""

    @Test
    fun theRulesReplyIsDecodedWithItsPreset() {
        val reply = GroupsWire.rulesReply(rulesReply())
        assertEquals(ListRules.CHORES, reply.rules)
        assertEquals("chores", reply.preset)
        assertEquals(3, reply.rev)
        assertFalse(reply.followGroup)
        assertTrue(reply.inGroup)
        assertEquals(group, reply.groupId)
        // A list-only member's reply never names the group.
        assertNull(
            GroupsWire.rulesReply(rulesReply().replace("\"groupId\":\"${group.toString().lowercase()}\"", "\"groupId\":null")).groupId,
        )
    }

    @Test
    fun theHistoryPageIsDecodedWithWhoAddedTickedAndRemoved() {
        val l = list.toString().lowercase()
        val i = item.toString().lowercase()
        val page =
            GroupsWire.historyPage(
                """{"listId":"$l","cursor":"2026-12-01T10:00:00Z|$i","canEmpty":false,"entries":[{"id":"$i","name":"Milk","emoji":"x",
                "quantity":2,"unit":"each","notes":null,"addedBy":"Sam","addedById":"${"A".repeat(8)}-0000-4000-8000-000000000001",
                "addedAt":"2026-12-01T09:00:00Z","checkedBy":"Alex","checkedById":null,"checkedAt":"2026-12-02T09:00:00Z",
                "crossedOutBy":null,"crossedOutAt":null,"kind":"cleared","removedById":null,"removedAt":"2026-12-03T09:00:00Z",
                "removedBy":"Alex","canRestore":true}]}""",
            )
        val entry = page.entries.single()
        assertEquals("Milk", entry.name)
        assertEquals("cleared", entry.kind)
        assertEquals("Sam", entry.addedBy)
        assertEquals("Alex", entry.removedBy)
        assertEquals(2.0, entry.quantity)
        assertTrue(entry.canRestore)
        assertEquals("aaaaaaaa-0000-4000-8000-000000000001", entry.addedById)
        assertEquals("2026-12-01T10:00:00Z|$i", page.cursor)
        assertFalse(page.canEmpty)
        // The limit never passes the server's 200.
        assertEquals(200, (GroupsWire.historyBody(list, null, 5000)["p_limit"] as kotlinx.serialization.json.JsonPrimitive).content.toInt())
    }

    @Test
    fun everyRefusalHasItsReasonAndWords() {
        fun reason(
            code: String,
            hint: String?,
        ) = GroupError.from(403, """{"code":"$code","message":"x","hint":${hint?.let { "\"$it\"" }}}""")
        assertEquals(GroupError.Reason.NOT_ADMIN, reason("42501", "not_admin").reason)
        assertEquals(GroupError.Reason.OWNER_ONLY, reason("42501", "owner_only").reason)
        assertEquals(GroupError.Reason.FORBIDDEN, reason("42501", "forbidden").reason)
        assertEquals(GroupError.Reason.ACCOUNT_UNAVAILABLE, reason("42501", "account_unavailable").reason)
        assertEquals(GroupError.Reason.INVALID_REQUEST, reason("22023", "invalid_request").reason)
        assertEquals(GroupError.Reason.UNAVAILABLE, reason("PGRST202", null).reason)
        val hints =
            mapOf(
                "group_top_level" to GroupError.Reason.GROUP_TOP_LEVEL,
                "in_group" to GroupError.Reason.IN_GROUP,
                "not_a_group" to GroupError.Reason.NOT_A_GROUP,
                "in_other_group" to GroupError.Reason.IN_OTHER_GROUP,
                "group_missing" to GroupError.Reason.GROUP_MISSING,
                "other_owner" to GroupError.Reason.OTHER_OWNER,
                "has_children" to GroupError.Reason.HAS_CHILDREN,
                "has_bills" to GroupError.Reason.HAS_BILLS,
                "too_many" to GroupError.Reason.TOO_MANY,
            )
        for ((hint, expected) in hints) {
            val error = reason("23514", hint)
            assertEquals(expected, error.reason)
            assertTrue(error.text()!!.isNotEmpty())
        }
        assertNull(reason("42501", "forbidden").text(), "a list that's gone from this account shows nothing")
        assertEquals(GroupText.ONLY_ADMINS, reason("42501", "not_admin").text())
    }

    @Test
    fun aRefusalIsThrownAndADeletingAccountGetsTheExistingHandling() {
        runBlocking {
            reply("""{"code":"42501","message":"Only admins can do this","hint":"not_admin"}""", 403)
            assertEquals(GroupError.Reason.NOT_ADMIN, assertFailsWith<GroupError> { client.restore(list, listOf(item)) }.reason)
            reply("""{"code":"42501","message":"Account unavailable","hint":"account_unavailable"}""", 403)
            val deleting = assertFailsWith<SupabaseError.Http> { client.history(list) }
            assertEquals(SupabaseError.ACCOUNT_UNAVAILABLE_MESSAGE, deleting.message)
        }
    }

    @Test
    fun aRemovalAskedBackWithItsDeletedAtTellsRefusedFromRemoved() {
        runBlocking {
            reply("""[{"id":"${item.toString().lowercase()}","deleted_at":"2026-12-18T12:00:00Z"}]""")
            assertEquals(ItemRemoval.REMOVED, rest.removeListItem(item))
            // Accepted but not applied: the row comes back live.
            reply("""[{"id":"${item.toString().lowercase()}","deleted_at":null}]""")
            assertEquals(ItemRemoval.REFUSED, rest.removeListItem(item))
            reply("[]")
            assertEquals(ItemRemoval.NO_ROW, rest.removeListItem(item))
        }
        val sent = take()
        assertEquals("PATCH", sent.method)
        assertEquals("id=eq.${item.toString().lowercase()}&select=id,deleted_at", URLDecoder.decode(sent.url.encodedQuery!!, "UTF-8"))
    }

    @Test
    fun aTickAskedBackReadsThePendingAndStoredState() {
        runBlocking {
            reply(
                """[{"id":"${item.toString().lowercase()}","is_checked":false,"tick_pending_by":"aaaaaaaa-0000-4000-8000-000000000001","crossed_out_at":null}]""",
            )
            val stored =
                rest.patchListItemRowStored(
                    item,
                    Json.parseToJsonElement("""{"is_checked":true}""") as kotlinx.serialization.json.JsonObject,
                )!!
            assertFalse(stored.isChecked)
            assertEquals("aaaaaaaa-0000-4000-8000-000000000001", stored.tickPendingBy)
            reply("[]")
            assertNull(
                rest.patchListItemRowStored(
                    item,
                    Json.parseToJsonElement("""{"is_checked":true}""") as kotlinx.serialization.json.JsonObject,
                ),
            )
        }
        val sent = take()
        assertEquals(
            "id=eq.${item.toString().lowercase()}&deleted_at=is.null&select=id,is_checked,tick_pending_by,crossed_out_at",
            URLDecoder.decode(sent.url.encodedQuery!!, "UTF-8"),
        )
    }

    @Test
    fun theGroupPullAsksForLiveListsAndKnownTombstones() {
        val g = group.toString().lowercase()
        assertEquals(
            "/rest/v1/grocery_lists?group_id=eq.$g&deleted_at=is.null&select=*&order=id.asc&limit=${SupabaseRest.TREE_PAGE_LIMIT}",
            SupabaseRest.groupPath(group, emptyList()),
        )
        val known = SupabaseRest.groupPath(group, listOf(list, group))
        assertTrue(known.contains("or=(deleted_at.is.null,id.in.(${list.toString().lowercase()}))"), known)
    }

    @Test
    fun theMembersStateNamesTheGroupAndItsPeopleOnlyWhenTheCallerMaySeeThem() {
        val g = group.toString().lowercase()
        val l = list.toString().lowercase()
        val body =
            """{"listId":"$l","ownerId":"$g","isTrip":false,"myRole":"editor","canManageMembers":false,"canManageAdmins":false,
            "canTransfer":false,"successorId":null,"isGroup":false,"groupId":"$g","members":[{"userId":"$g","role":"owner","displayName":"Ada",
            "joinedAt":null,"isAdmin":false}],"groupMembers":[{"userId":"$l","role":"editor","displayName":"Sam","joinedAt":null,"isAdmin":true}]}"""
        val state = MembershipWire.state(body)
        assertEquals(group, state.groupId)
        assertEquals("Sam", state.groupMembers.single().displayName)
        assertTrue(state.groupMembers.single().isAdmin)
        // A list-only member's state has neither (D8), and an older server's has no such keys at all.
        val plain =
            MembershipWire.state(
                body.replace("\"groupId\":\"$g\"", "\"groupId\":null").replace(Regex(",\"groupMembers\":.*\\]"), ""),
            )
        assertNull(plain.groupId)
        assertTrue(plain.groupMembers.isEmpty())
        assertFalse(plain.isGroup)
    }

    @Test
    fun inGroupRefusalsSayWhatToDoOnTheGroup() {
        val body = """{"code":"23514","hint":"in_group","message":"clearlist_members: transfer the group instead"}"""
        val refusal = MembershipError.from(400, body)
        assertEquals(MembershipError.Reason.IN_GROUP, refusal.reason)
        assertEquals("This list is in a folder. Transfer the folder instead.", refusal.text(trip = false, leaving = false))
        assertEquals("This list is in a folder. Leave the folder instead.", refusal.text(trip = false, leaving = true))
        assertTrue(refusal.text() != null, "it is not a silent refusal")
    }

    @Test
    fun theRulesReplyNamesTheRootAndTheServersPreset() {
        val reply =
            GroupsWire.rulesReply(
                """{"listId":"R1A2B3C4-0000-4000-8000-000000000001","rules":{"membersAdd":true,"membersTick":true,"tickApproval":true,"membersClear":false,"membersDeleteOwn":false},"followGroup":false,"inGroup":false,"groupId":null,"rev":3,"preset":"chores"}"""
                    .replace(
                        "R1A2",
                        "a1a2",
                    ),
            )
        assertEquals(UUID.fromString("a1a2b3c4-0000-4000-8000-000000000001"), reply.listId)
        assertEquals("chores", reply.preset)
        assertEquals(3, reply.rev)
        assertEquals(ListRules.CHORES, reply.rules)
    }
}
