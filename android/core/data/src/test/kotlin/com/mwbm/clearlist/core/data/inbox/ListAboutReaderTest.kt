package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.data.DeviceExport
import com.mwbm.clearlist.core.data.InMemoryStore
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationLearningState
import com.mwbm.clearlist.core.featureslogic.ListLockReason
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AskClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Let the AI See My Lists" (API_CONTRACT §20), with the cases of iOS's `ListAboutTests`: nothing is sent while it is
 * off, each list is read once, which lists go and what of them, what ends a round, and what turning off, signing out and
 * removing words leave. Everything here is made up.
 */
class ListAboutReaderTest {
    /** A stand-in for the `assistant` function's `lists` ops. It keeps every body it was sent. */
    private class Server {
        val bodies = mutableListOf<JsonObject>()
        var available = true
        var consent = false
        var offline = false
        val locks = mutableMapOf<String, String>()

        /** A refusal for each coming `lists` call, in order; null answers it. */
        val refusals = ArrayDeque<Pair<Int, String>?>()
        var skipped = emptyMap<String, String>()
        var words = listOf("bird watching", "nature")

        /** Runs before a `lists` call is answered. */
        var meanwhile: suspend () -> Unit = {}

        val ops get() = bodies.map { it.getValue("op").jsonPrimitive.content }
        val asked get() = sent("lists")
        val menus get() = sent("lists_menu")

        private fun sent(op: String) =
            bodies.filter { it.getValue("op").jsonPrimitive.content == op }.map { body ->
                body.getValue("lists").jsonArray.map { it.jsonObject }
            }

        private fun rows() =
            JsonArray(
                locks.map { (id, state) ->
                    buildJsonObject {
                        put("id", id)
                        put("state", state)
                    }
                },
            )

        suspend fun post(body: JsonObject): HttpResponse {
            bodies += body
            if (offline) throw IOException("offline")
            when (ops.last()) {
                "lists_menu" -> return HttpResponse(200, """{"v":1,"kept":1,"left_out":[]}""")
                "lists_private" -> {
                    for (row in body.getValue("set").jsonArray.map { it.jsonObject }) {
                        val id = row.getValue("id").jsonPrimitive.content
                        val state = row.getValue("state").jsonPrimitive.content
                        if (state == "auto") locks -= id else locks[id] = state
                    }
                    return HttpResponse(200, """{"v":1,"private":${rows()}}""")
                }
                "lists" -> Unit
                else -> {
                    if (ops.last() == "lists_consent") consent = body["version"]?.jsonPrimitive?.contentOrNull == "2"
                    val agreed = if (consent) "2" else "null"
                    return HttpResponse(
                        200,
                        """{"v":1,"available":$available,"consent":$consent,"consent_version":2,"agreed":$agreed,"menu":true,"private":${rows()}}""",
                    )
                }
            }
            meanwhile()
            refusals.removeFirstOrNull()?.let { (status, code) -> return HttpResponse(status, """{"v":1,"code":"$code"}""") }
            val rows =
                asked.last().map { list ->
                    val id = list.getValue("id").jsonPrimitive.content
                    buildJsonObject {
                        put("id", id)
                        put("words", if (id in skipped) JsonNull else JsonArray(words.map(::JsonPrimitive)))
                        put("skipped", skipped[id])
                    }
                }
            return HttpResponse(
                200,
                buildJsonObject {
                    put("v", 1)
                    put("lists", JsonArray(rows))
                }.toString(),
            )
        }
    }

    private class Rig {
        val server = Server()
        val prefs = InMemoryPreferenceStore()
        var scope = "ada"
        var allowed = true
        var today = 100
        val lists = mutableListOf<ClearList>()
        val items = mutableMapOf<ListKey, List<ListItem>>()
        val memory get() = FilingMemory(prefs, scope)
        val about get() = memory.about
        val reader =
            ListAboutReader(
                client = { AskClient { body, _ -> server.post(body) } },
                scope = { scope },
                places = { InboxPlaces(lists.toList(), it, { list -> !list.isSharedViewer }) },
                items = { items.toMap() },
                memory = { FilingMemory(prefs, it) },
                isAllowed = { allowed },
                today = { today },
                locale = { "en-GB" },
                background = TestScope(),
            )
        val state get() = reader.state.value

        fun list(
            name: String,
            contents: List<String> = listOf("Hide", "Scope", "Tripod"),
            change: (ClearList) -> ClearList = { it },
        ): ClearList {
            val list = change(ClearList(name = name, backupAccountScope = "ada"))
            lists += list
            items[list.key] =
                contents.mapIndexed { index, item -> ListItem(name = item, createdAt = Instant.ofEpochSecond(index.toLong())) }
            return list
        }

        fun rename(
            list: ClearList,
            name: String,
        ) {
            lists.replaceAll { if (it.id == list.id) it.copy(name = name) else it }
        }

        fun words(
            list: ClearList,
            name: String = list.name,
        ) = about?.words(list.id.toString(), name)

        /** Agrees, and taps Done on the step that follows. */
        suspend fun on() {
            reader.turnOn()
            reader.finishReview()
        }
    }

    private fun shared(role: ShareRole): (ClearList) -> ClearList =
        { it.copy(isSharedRemotely = true, sharedAccountScope = "ada", shareRole = role, backupAccountScope = null) }

    @Test
    fun `while it is off nothing is sent`() =
        runTest {
            val rig = Rig()
            rig.list("Hide notes")
            rig.reader.run()
            rig.reader.run(byHand = true)
            rig.reader.turnOff()
            assertTrue(rig.server.bodies.isEmpty())
            // Nor where V2, the inbox or the server's own switch is off: not even whether it is there.
            rig.allowed = false
            rig.reader.load()
            assertTrue(rig.server.bodies.isEmpty() && !rig.state.isOn)
            // A guest has no account to agree for.
            rig.allowed = true
            rig.scope = ClearList.GUEST_SCOPE
            rig.reader.load()
            rig.on()
            assertTrue(rig.server.bodies.isEmpty())
        }

    @Test
    fun `turning it on records the agreement, then reads each list once`() =
        runTest {
            val rig = Rig()
            val hide = rig.list("Hide notes")
            rig.on()
            assertEquals(listOf("lists_consent", "lists", "lists_menu"), rig.server.ops)
            assertEquals(
                "2",
                rig.server.bodies[0]
                    .getValue("version")
                    .jsonPrimitive.content,
            )
            assertEquals(
                "en-GB",
                rig.server.bodies[1]
                    .getValue("locale")
                    .jsonPrimitive.content,
            )
            assertEquals(listOf("bird watching", "nature"), rig.words(hide))
            assertTrue(rig.state.isOn && !rig.state.isReading && rig.state.read == 1 && rig.state.waiting == 0)
            // Editing it, another day, another start of the app: not again.
            rig.items[hide.key] = listOf(ListItem(name = "Binoculars"))
            rig.today++
            rig.reader.run()
            rig.reader.run(byHand = true)
            assertEquals(1, rig.server.asked.size)
            // A new list is.
            rig.list("Second list")
            rig.reader.run()
            assertEquals(listOf(1, 1), rig.server.asked.map { it.size })
        }

    @Test
    fun `without the server's yes it stays off`() =
        runTest {
            val rig = Rig()
            rig.list("Hide notes")
            rig.server.available = false
            rig.on()
            assertEquals(ListAboutState.Problem.UNAVAILABLE, rig.state.problem)
            assertEquals(listOf("lists_consent"), rig.server.ops)
            rig.server.offline = true
            rig.on()
            assertEquals(ListAboutState.Problem.OFFLINE, rig.state.problem)
            assertTrue(!rig.state.isOn && rig.about == null && rig.server.asked.isEmpty())
        }

    @Test
    fun `only lists that may go are sent, and only what is needed of them`() =
        runTest {
            val rig = Rig()
            val mine = rig.list("Hide notes", (1..15).map { "Bird $it" }) { it.copy(listType = ListType.TODO) }
            val shared = rig.list("Shared", listOf("Somebody's words", "Two", "Three"), shared(ShareRole.EDITOR))
            rig.list("Only here") { it.copy(backupAccountScope = null) }
            rig.list("Another account's") { it.copy(backupAccountScope = "ben") }
            rig.list("Kept") { it.copy(id = keptListId("ada")) }
            rig.list("Archived") { it.copy(isArchived = true) }
            rig.list("Template") { it.copy(isTemplate = true) }
            rig.list("Only viewed", change = shared(ShareRole.VIEWER))
            rig.list("Stop") { it.copy(parentListId = UUID.randomUUID()) }
            rig.list("Two things only", listOf("A", "B"))
            val long = rig.list("🦉".repeat(100))
            rig.server.locks[shared.id.toString()] = "open"
            rig.on()
            val sent =
                rig.server.asked
                    .single()
                    .associateBy { it.getValue("id").jsonPrimitive.content }
            assertEquals(setOf(mine, shared, long).map { it.id.toString() }.toSet(), sent.keys)
            val own = sent.getValue(mine.id.toString()).getValue("own").jsonObject
            assertEquals(setOf("name", "kind", "items"), own.keys)
            assertEquals("todo", own.getValue("kind").jsonPrimitive.content)
            assertEquals((4..15).reversed().map { "Bird $it" }, own.getValue("items").jsonArray.map { it.jsonPrimitive.content })
            // A shared list's words aren't sent: the server reads what this person may send of it.
            assertEquals(JsonObject(mapOf("id" to JsonPrimitive(shared.id.toString()), "own" to JsonNull)), sent[shared.id.toString()])
            val name =
                sent
                    .getValue(long.id.toString())
                    .getValue("own")
                    .jsonObject
                    .getValue("name")
                    .jsonPrimitive.content
            assertEquals("🦉".repeat(60), name)
        }

    private fun Rig.client() = AskClient { body, _ -> server.post(body) }

    @Test
    fun `a phone never asked to read lists still learns the locks for Ask`() =
        runTest {
            val rig = Rig()
            val mine = rig.list("Narrowboat").id.toString()
            val theirs = rig.list("Flat", change = shared(ShareRole.EDITOR)).id.toString()
            assertTrue(!rig.reader.locksKnown() && rig.reader.leftOutIds().isEmpty())
            rig.server.offline = true
            rig.reader.readLocks(rig.client())
            assertFalse(rig.reader.locksKnown())
            rig.server.offline = false
            rig.server.locks[mine] = "private"
            rig.reader.readLocks(rig.client())
            // Only what the person locked: the shared one is as before.
            assertTrue(rig.reader.locksKnown() && !rig.state.isOn)
            assertEquals(setOf(mine), rig.reader.leftOutIds())
            // Having them is no reason to ask again each time the app comes forward.
            rig.reader.comeForward()
            assertEquals(listOf("lists_status", "lists_status"), rig.server.ops)
            // Settings keeps them too.
            rig.server.locks.clear()
            rig.server.locks[theirs] = "private"
            rig.reader.load()
            assertEquals(setOf(theirs), rig.reader.leftOutIds())
            // A guest has no account to keep any.
            rig.scope = ClearList.GUEST_SCOPE
            assertTrue(rig.reader.locksKnown())
        }

    @Test
    fun `the locks the person set outlive the switch`() =
        runTest {
            val rig = Rig()
            val mine = rig.list("Narrowboat").id.toString()
            val other = rig.list("Loft").id.toString()
            val theirs = rig.list("Flat", change = shared(ShareRole.EDITOR)).id.toString()
            rig.on()
            rig.reader.setPrivate(mine, true)
            assertEquals(setOf(mine, theirs), rig.reader.leftOutIds())
            rig.reader.turnOff()
            assertTrue(rig.reader.locksKnown())
            assertEquals(setOf(mine), rig.reader.leftOutIds())
            assertFalse(other in rig.reader.leftOutIds())
        }

    private fun menuIds(server: Server) =
        server.menus
            .last()
            .map { it.getValue("id").jsonPrimitive.content }
            .toSet()

    @Test
    fun `a private list goes in nothing, and the menu has no item names`() =
        runTest {
            val rig = Rig()
            val open = rig.list("Hide notes")
            val health = rig.list("Surgery", listOf("Prescription", "Blood test results", "Slippers"))
            val theirs = rig.list("Shared", change = shared(ShareRole.EDITOR))
            val here = rig.list("Only here") { it.copy(backupAccountScope = null) }
            rig.on()
            assertEquals(setOf(open.id.toString()), menuIds(rig.server))
            assertEquals(
                setOf("id", "name", "kind", "words", "shared"),
                rig.server.menus
                    .last()
                    .single()
                    .keys,
            )
            assertEquals(
                listOf(open.id.toString()),
                rig.server.asked
                    .single()
                    .map { it.getValue("id").jsonPrimitive.content },
            )
            assertEquals(setOf(health, theirs, here).map { it.id.toString() }.toSet(), rig.state.privateIds)
            assertEquals(rig.state.privateIds, rig.reader.leftOutIds())
            // One kept only on this phone can't be unlocked.
            rig.reader.setPrivate(here.id.toString(), false)
            assertFalse("lists_private" in rig.server.ops)
            rig.reader.setPrivate(theirs.id.toString(), false)
            assertEquals("open", rig.server.locks[theirs.id.toString()])
            assertEquals(setOf(open, theirs).map { it.id.toString() }.toSet(), menuIds(rig.server))
        }

    @Test
    fun `a lock shows as on only once the server has it`() =
        runTest {
            val rig = Rig()
            val list = rig.list("Hide notes")
            val id = list.id.toString()
            rig.on()
            rig.server.offline = true
            rig.reader.setPrivate(id, true)
            val lock =
                rig.state.lists
                    .single()
                    .lock
            assertTrue(!lock.isOn && lock.isUnsaved && rig.state.isUnsaved)
            // Already left out of everything this phone sends.
            assertEquals(setOf(id), rig.reader.leftOutIds())
            rig.server.offline = false
            rig.reader.run()
            assertTrue(
                rig.state.lists
                    .single()
                    .lock.isOn &&
                    !rig.state.isUnsaved,
            )
            assertEquals("private", rig.server.locks[id])
            assertTrue(
                rig.server.menus
                    .last()
                    .isEmpty(),
            )
        }

    @Test
    fun `no list is sent between Continue and Done`() =
        runTest {
            val rig = Rig()
            rig.list("Hide notes")
            val second = rig.list("Second")
            rig.reader.turnOn()
            // Left there: the app coming forward, a change to the lists, Settings again.
            rig.reader.run()
            rig.reader.run(byHand = true)
            rig.reader.comeForward()
            assertTrue(rig.state.isOn && rig.state.isReviewDue)
            assertEquals(setOf("lists_consent", "lists_status"), rig.server.ops.toSet())
            // A lock set on the page reaches the server before the menu.
            rig.reader.setPrivate(second.id.toString(), true)
            assertEquals("lists_private", rig.server.ops.last())
            rig.reader.finishReview()
            assertFalse(rig.state.isReviewDue)
            val ops = rig.server.ops
            assertTrue(ops.indexOf("lists_private") < ops.indexOf("lists_menu"))
            assertEquals(
                1,
                rig.server.menus
                    .single()
                    .size,
            )
            assertEquals(
                1,
                rig.server.asked
                    .single()
                    .size,
            )
        }

    @Test
    fun `a shared list renamed by somebody else is private again before the new name goes`() =
        runTest {
            val rig = Rig()
            val theirs = rig.list("Shared", change = shared(ShareRole.EDITOR))
            val id = theirs.id.toString()
            rig.on()
            rig.reader.setPrivate(id, false)
            assertEquals(setOf(id), menuIds(rig.server))
            // Renamed here by the person: it stays unlocked.
            rig.memory.renamedHere(id, "Shared", "Ours")
            rig.rename(theirs, "Ours")
            rig.reader.run()
            assertEquals(setOf(id), menuIds(rig.server))
            val sent = rig.server.bodies.size
            rig.rename(theirs, "Theirs now")
            rig.reader.run()
            val lock =
                rig.state.lists
                    .single()
                    .lock
            assertTrue(lock.isOn && lock.reason == ListLockReason.RENAMED)
            assertFalse(id in rig.server.locks)
            assertTrue(
                rig.server.bodies
                    .drop(sent)
                    .none { "Theirs now" in it.toString() },
            )
            assertEquals(
                "lists_private",
                rig.server.bodies[sent]
                    .getValue("op")
                    .jsonPrimitive.content,
            )
            // Unlocked again, under the name it has now.
            rig.reader.setPrivate(id, false)
            assertEquals(setOf(id), menuIds(rig.server))
        }

    @Test
    fun `the earlier setting is dropped, and the switch starts off`() =
        runTest {
            val rig = Rig()
            rig.list("Hide notes")
            rig.memory.setAbout(on = true)
            rig.reader.comeForward()
            assertTrue(rig.about == null && !rig.state.isOn && !rig.memory.withdrawsAbout)
            assertEquals(ListAboutState.Problem.REPLACED, rig.state.problem)
            assertTrue(rig.server.asked.isEmpty() && rig.server.menus.isEmpty())
        }

    @Test
    fun `the suggestion is offered once`() =
        runTest {
            val rig = Rig()
            rig.reader.noteMiss()
            rig.reader.checkOffer()
            assertTrue(rig.state.isOfferDue && rig.state.isAvailable == true)
            rig.reader.dismissOffer()
            rig.reader.noteMiss()
            rig.reader.refresh()
            assertFalse(rig.state.isOfferDue)
        }

    @Test
    fun `ten lists at a time, and the first refusal ends the round`() =
        runTest {
            val rig = Rig()
            repeat(25) { rig.list("List $it") }
            rig.server.refusals += listOf(null, 503 to "paused")
            rig.on()
            assertEquals(listOf(10, 10), rig.server.asked.map { it.size })
            assertEquals(Triple("paused", 10, 15), Triple(rig.state.stopped, rig.state.read, rig.state.waiting))
            // Not again by itself that day, though the app is opened again.
            rig.reader.run()
            assertEquals(2, rig.server.asked.size)
            rig.today++
            rig.reader.run()
            assertEquals(listOf(10, 10, 10, 5), rig.server.asked.map { it.size })
            assertEquals(Triple(null, 25, 0), Triple(rig.state.stopped, rig.state.read, rig.state.waiting))
            assertEquals(
                4,
                rig.server.bodies
                    .mapNotNull { it["unit"]?.jsonPrimitive?.content }
                    .toSet()
                    .size,
            )
        }

    @Test
    fun `a refusal says why, and their own tap tries again`() =
        runTest {
            val cases =
                listOf(
                    (429 to "limit_reached") to "limit",
                    (429 to "rate_limited") to "paused",
                    (403 to "ask_unavailable") to "unavailable",
                    (422 to "no_answer") to "failed",
                    (504 to "try_again") to "failed",
                )
            for ((refusal, reason) in cases) {
                val rig = Rig()
                rig.list("Hide notes")
                rig.server.refusals += refusal
                rig.on()
                assertEquals(reason, rig.state.stopped)
                assertTrue(rig.state.isOn && rig.server.asked.size == 1)
                rig.reader.run()
                assertEquals(1, rig.server.asked.size)
                rig.reader.run(byHand = true)
                assertTrue(rig.server.asked.size == 2 && rig.state.stopped == null && rig.state.read == 1)
            }
        }

    @Test
    fun `a list that never gets an answer is asked about three times at most`() =
        runTest {
            val rig = Rig()
            val bad = rig.list("Hide notes")
            val gone = rig.list("Not there yet")
            rig.server.skipped = mapOf(gone.id.toString() to "not_found")
            rig.server.refusals += List(2) { 502 to "no_answer" }
            rig.on()
            repeat(6) {
                rig.today++
                rig.reader.run()
            }
            assertEquals(listOf(2, 2, 2), rig.server.asked.map { it.size })
            assertTrue(rig.words(bad)!!.isNotEmpty())
            assertEquals(
                3,
                rig.about!!
                    .lists
                    .getValue(gone.id.toString())
                    .reads,
            )
        }

    @Test
    fun `offline is not a refusal`() =
        runTest {
            val rig = Rig()
            rig.list("Hide notes")
            rig.reader.turnOn()
            rig.server.offline = true
            rig.reader.finishReview()
            assertTrue(rig.state.stopped == "offline" && rig.about!!.lists.isEmpty())
            rig.server.offline = false
            rig.reader.run()
            assertTrue(rig.state.stopped == null && rig.state.read == 1)
        }

    @Test
    fun `a renamed list is read once more, and its old words stop counting`() =
        runTest {
            val rig = Rig()
            val list = rig.list("Hide notes")
            rig.on()
            rig.rename(list, "HIDE notes!")
            rig.reader.run()
            assertEquals(1, rig.server.asked.size)
            assertNotNull(rig.words(list, "HIDE notes!"))
            rig.rename(list, "Loft")
            assertNull(rig.words(list, "Loft"))
            rig.server.words = listOf("storage")
            rig.reader.run()
            assertEquals(listOf("storage"), rig.words(list, "Loft"))
            for (name in listOf("Cellar", "Attic", "Shed")) {
                rig.rename(list, name)
                rig.reader.run()
            }
            assertEquals(ListsAbout.MAX_READS, rig.server.asked.size)
        }

    @Test
    fun `removed words stay removed`() =
        runTest {
            val rig = Rig()
            val one = rig.list("Hide notes")
            val two = rig.list("Second")
            rig.on()
            rig.memory.changeAbout { it.remove("nature", one.id.toString()) }
            assertEquals(listOf("bird watching"), rig.words(one))
            rig.memory.changeAbout(ListsAbout::cleared)
            rig.rename(one, "Another name")
            rig.reader.run(byHand = true)
            assertEquals(1, rig.server.asked.size)
            assertEquals(emptyList<String>(), rig.words(two))
            // "Forget" and "Reset" take the words too, and leave the setting as the person has it.
            rig.memory.changeAbout { it.record("x", "X", listOf("y"), missing = false, today = 1) }
            rig.memory.write("tiles", Destination(false, "list", "x"))
            rig.memory.forgetLearning()
            assertEquals(
                emptyList<String>(),
                rig.about!!
                    .lists
                    .getValue("x")
                    .words,
            )
            assertEquals(1, rig.memory.rules.size)
            rig.memory.reset()
            assertTrue(rig.memory.isEmpty && rig.about != null)
        }

    @Test
    fun `turning it off removes every word and withdraws`() =
        runTest {
            val rig = Rig()
            rig.list("Hide notes")
            rig.on()
            rig.server.offline = true
            rig.reader.turnOff()
            assertTrue(!rig.state.isOn && rig.about == null && rig.memory.withdrawsAbout)
            // The server hears of it when it can be reached, and nothing else is sent.
            rig.server.offline = false
            rig.reader.run()
            assertTrue(!rig.server.consent && !rig.memory.withdrawsAbout)
            rig.reader.run()
            assertEquals(listOf("lists_consent", "lists", "lists_menu", "lists_consent", "lists_consent"), rig.server.ops)
        }

    @Test
    fun `an answer that comes after it was turned off or signed out is dropped`() =
        runTest {
            val off = Rig()
            off.list("Hide notes")
            off.server.meanwhile = { off.reader.turnOff() }
            off.on()
            assertTrue(off.about == null && !off.state.isOn)

            val out = Rig()
            out.list("Hide notes")
            out.server.meanwhile = {
                removeAccountNotes("ada", out.prefs) // what signing out and deleting the account do
                out.scope = "ben"
            }
            out.on()
            assertNull(out.prefs.getString("clearlist.filing.ada"))
            assertNull(out.about)
        }

    @Test
    fun `withdrawn on another device, it is off here too`() =
        runTest {
            val rig = Rig()
            rig.list("Hide notes")
            rig.on()
            rig.server.consent = false
            rig.reader.load()
            assertTrue(!rig.state.isOn && rig.about == null)
            assertEquals(ListAboutState.Problem.ENDED_ELSEWHERE, rig.state.problem)

            rig.reader.turnOn()
            rig.server.refusals += 403 to "consent_required"
            rig.reader.finishReview()
            assertTrue(!rig.state.isOn && rig.about == null)
        }

    @Test
    fun `the words reach the ranking and the download, and only under their name`() =
        runTest {
            val rig = Rig()
            val list = rig.list("Blue tin")
            rig.list("Front desk", emptyList())
            rig.on()
            rig.memory.changeAbout { it.record(rig.lists[1].id.toString(), "Front desk", listOf("tax returns"), false, 100) }
            val save = InboxItemSave(UUID.randomUUID(), "Wing guide", null, JsonObject(emptyMap()))

            fun field(name: String): String? {
                val now = rig.lists.map { if (it.id == list.id) it.copy(name = name) else it }
                val containers = now.map { DestinationContainer(id = it.id.toString(), name = it.name, kind = "list") }
                return saveModel(
                    save,
                    null,
                    containers,
                    now,
                    { emptyList() },
                    "ada",
                    "2027-01-01",
                    DestinationLearningState(),
                    null,
                    belongs = listOf("bird watching"),
                    about = rig.about,
                ).suggestions.firstOrNull { it.id == list.id.toString() }?.takeIf { it.reason == "purpose" }?.field
            }
            assertEquals("about", field("Blue tin"))
            assertNull(field("Red tin"))

            val store = InMemoryStore()
            store.put(list)
            val file = DeviceExport(store, about = { FilingMemory(rig.prefs, it).about }) { flowOf(emptyList()) }.json("ada")
            val reading =
                Json
                    .parseToJsonElement(file.toString(Charsets.UTF_8))
                    .jsonObject
                    .getValue("list_readings")
                    .jsonArray
                    .single()
                    .jsonObject
            assertEquals(listOf("bird watching", "nature"), reading.getValue("words").jsonArray.map { it.jsonPrimitive.content })
            // Off, there is nothing to rank by.
            rig.reader.turnOff()
            assertNull(field("Blue tin"))
        }

    @Test
    fun `memory from before this reads as off`() {
        val prefs = InMemoryPreferenceStore()
        prefs.putString("clearlist.filing.ada", """{"labels":{},"chosen":["a"],"rules":[],"refused":[]}""")
        val memory = FilingMemory(prefs, "ada")
        assertEquals(setOf("a"), memory.chosen)
        assertFalse(memory.withdrawsAbout)
        assertNull(memory.about)
    }
}
