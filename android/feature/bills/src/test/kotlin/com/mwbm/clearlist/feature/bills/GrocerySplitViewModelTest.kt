package com.mwbm.clearlist.feature.bills

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.BillStore
import com.mwbm.clearlist.core.data.BillStoreError
import com.mwbm.clearlist.core.data.GrocerySplit
import com.mwbm.clearlist.core.data.GrocerySplitRequest
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillWords
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.feature.bills.BillEditorForm.Person
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** The grocery split sheet's server and list, scripted: nothing here reaches a real server. */
internal class ScriptedSplitEnvironment : GrocerySplitEnvironment {
    override var myUserId: String = "00000000-0000-4000-8000-0000000000a1"
    override var myName: String = "Alex"
    override val deviceCurrency: String = "GBP"
    override val zone: ZoneId = ZoneId.of("Europe/London")
    var members: List<ListShareMember> = emptyList()
    var items: List<ListItem> = emptyList()

    /** The server's answer to the adders; null: it can't be reached. */
    var adders: Map<UUID, String>? = emptyMap()
    val askedAdders = mutableListOf<List<UUID>>()
    var existing: BillSnapshot? = null

    override suspend fun members(listId: UUID): List<ListShareMember> = members

    override suspend fun items(list: ClearList): List<ListItem> = items

    override suspend fun itemAdders(
        listId: UUID,
        itemIds: List<UUID>,
    ): Map<UUID, String> {
        askedAdders += itemIds
        return adders ?: error("offline")
    }

    override fun existingSplit(
        receiptId: UUID,
        list: ClearList,
    ): BillSnapshot? = existing

    /** The split the server kept, by the refused bill it replaces (null: that bill is still there). */
    val kept = MutableStateFlow<Map<UUID, BillSnapshot>>(emptyMap())
    val watched = mutableListOf<UUID>()

    override fun replacement(
        saved: UUID,
        receiptId: UUID,
        list: ClearList,
    ): Flow<BillSnapshot?> {
        watched += saved
        return kept.map { it[saved] }
    }
}

/**
 * The grocery split sheet's view model (holiday plan M9.9; iOS `GrocerySplitSheet.match` and `GrocerySplitFlowTests`): the draft the editor
 * starts from, the adders asked only for the items nobody is assigned (any failure meaning offline), the members with the device user
 * first, and the split already there. Names are sentences.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class GrocerySplitViewModelTest {
    private val me = "00000000-0000-4000-8000-0000000000a1"
    private val sam = "00000000-0000-4000-8000-00000000005a"
    private val jo = "00000000-0000-4000-8000-00000000005b"
    private val list = ClearList(name = "Split shop", isSharedRemotely = true, sharedAccountScope = "scope")

    @After
    fun tearDown() {
        if (::room.isInitialized) room.close()
        Dispatchers.resetMain()
    }

    private fun line(
        name: String,
        total: Double,
    ) = GrocerySplit.Receipt.Item(UUID.randomUUID(), name, name.lowercase(), 1, total, total)

    private fun receipt(vararg items: GrocerySplit.Receipt.Item) =
        GrocerySplit.Receipt(
            UUID.randomUUID(),
            "Split Shop Tesco",
            Instant.parse("2026-11-12T10:30:00Z"),
            "GBP",
            items.sumOf {
                it.totalPrice
            },
            null,
            items.toList(),
        )

    private fun item(
        name: String,
        order: Int,
        assignedTo: String? = null,
        userId: String? = null,
        addedBy: String? = null,
    ) = ListItem(name = name, sortOrder = order, assignedTo = assignedTo, assignedToUserId = userId, addedBy = addedBy)

    private fun member(
        id: String,
        name: String?,
    ) = ListShareMember("row-$id", list.id.toString(), id, "editor", name)

    private fun TestScope.sheet(
        env: ScriptedSplitEnvironment,
        receipt: GrocerySplit.Receipt,
    ): GrocerySplitViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val vm = GrocerySplitViewModel(GrocerySplitRequest(list, GrocerySplitRequest.Kind.Split(receipt)), env)
        vm.start(BillWords.ENGLISH)
        return vm
    }

    /** The iOS UI test's shop: Milk is Sam's, Eggs were added by Jo, Rice is unrelated; Bread is on the receipt only. */
    private fun splitShop() =
        ScriptedSplitEnvironment().apply {
            members = listOf(member(me, "Alex"), member(sam, "Sam"), member(jo, "Jo"))
            items = listOf(item("Milk", 0, assignedTo = "Sam", userId = sam), item("Eggs", 1, addedBy = "Jo"), item("Rice", 2))
            adders = null
        }

    @Test
    fun `the sheet matches the lines to the people and starts the editor from that`() =
        runTest {
            val env = splitShop()
            val vm = sheet(env, receipt(line("Milk", 1.75), line("Eggs", 3.25), line("Bread", 2.80)))
            assertNull("matching until the items are read", vm.state.value.prepared)
            runCurrent()
            val prepared = checkNotNull(vm.state.value.prepared)
            assertEquals(listOf("Milk", "Eggs", "Bread"), prepared.draft.lines.map { it.name })
            assertEquals(
                listOf("Sam", "Jo", "Unclaimed"),
                prepared.draft.lines.map { l ->
                    l.claimants
                        .map { prepared.names[it] }
                        .joinToString()
                        .ifEmpty { "Unclaimed" }
                },
            )
            assertEquals("2 of 3 lines matched", 2, prepared.matchedLines)
            assertEquals(3, prepared.totalLines)
            assertTrue("the adders couldn't be asked, so names were used", prepared.offline)
        }

    @Test
    fun `the adders are asked only for items nobody is assigned and any failure goes offline`() =
        runTest {
            val env = splitShop()
            sheet(env, receipt(line("Milk", 1.75), line("Eggs", 3.25), line("Bread", 2.80)))
            runCurrent()
            // Only Eggs is open (Milk is Sam's, Rice matches no line), and the server was down.
            assertEquals(listOf(listOf(env.items[1].id)), env.askedAdders)

            val quiet =
                ScriptedSplitEnvironment().apply {
                    items = listOf(item("Milk", 0, assignedTo = "Sam", userId = sam))
                    members =
                        splitShop().members
                }
            val vm = sheet(quiet, receipt(line("Milk", 1.75)))
            runCurrent()
            assertTrue("nothing open: the server isn't asked", quiet.askedAdders.isEmpty())
            assertFalse("and the split isn't offline", checkNotNull(vm.state.value.prepared).offline)

            val answered = splitShop().apply { adders = mapOf(items[1].id to jo) }
            val online = sheet(answered, receipt(line("Eggs", 3.25)))
            runCurrent()
            val prepared = checkNotNull(online.state.value.prepared)
            assertFalse(prepared.offline)
            assertEquals(
                listOf(BillPerson.Member(jo)),
                prepared.draft.lines
                    .single()
                    .claimants,
            )
        }

    @Test
    fun `the members have the device user first under their real name`() =
        runTest {
            // The engine's members don't hold the device's user: they come in first, as the receipt's list names them.
            val env = splitShop().apply { members = listOf(member(sam, "Sam"), member(jo, " ")) }
            val vm = sheet(env, receipt(line("Milk", 1.75)))
            runCurrent()
            val prepared = checkNotNull(vm.state.value.prepared)
            assertEquals(listOf(BillPerson.Me, BillPerson.Member(sam), BillPerson.Member(jo)), prepared.people)
            assertEquals(listOf("You", "Sam", "Member"), prepared.people.map { prepared.names[it] })
        }

    @Test
    fun `an item assigned by name to the device user goes to You`() =
        runTest {
            // The engine doesn't hold the device's user, so their name comes from the sync engine: an item assigned to "Alex" by name is theirs.
            val env =
                splitShop().apply {
                    members = listOf(member(sam, "Sam"))
                    items = listOf(item("Milk", 0, assignedTo = "Alex"))
                }
            val vm = sheet(env, receipt(line("Milk", 1.75)))
            runCurrent()
            val prepared = checkNotNull(vm.state.value.prepared)
            assertEquals(
                listOf(BillPerson.Me),
                prepared.draft.lines
                    .single()
                    .claimants,
            )
            assertEquals(listOf(BillPerson.Me, BillPerson.Member(sam)), prepared.people)
        }

    @Test
    fun `the receipt's lines keep their order`() =
        runTest {
            val env = splitShop()
            val vm = sheet(env, receipt(line("Rice", 0.99), line("Bread", 2.80), line("Apples", 1.00), line("Milk", 1.75)))
            runCurrent()
            assertEquals(listOf("Rice", "Bread", "Apples", "Milk"), checkNotNull(vm.state.value.prepared).draft.lines.map { it.name })
        }

    @Test
    fun `a saved split goes on to its claim screen and a refused one opens the split already there`() =
        runTest {
            val bill = BillSnapshot(id = UUID.randomUUID(), currency = "GBP", receiptId = UUID.randomUUID())
            val env = splitShop().apply { existing = bill }
            val vm = sheet(env, receipt(line("Milk", 1.75)))
            runCurrent()
            val ref = BillRef(UUID.randomUUID(), list.id, true)
            vm.saved(ref)
            assertEquals(ref, vm.state.value.saved)
            vm.alreadySplit()
            assertTrue(vm.state.value.alreadySplit)
            assertEquals(BillRef(bill.id, list.id, true), vm.state.value.existing)
            vm.openExisting()
            assertFalse(vm.state.value.alreadySplit)
            assertEquals(BillRef(bill.id, list.id, true), vm.state.value.saved)
            // Dismissing instead leaves the editor where it was.
            val other = sheet(splitShop().apply { existing = bill }, receipt(line("Milk", 1.75)))
            runCurrent()
            other.alreadySplit()
            other.dismissAlreadySplit()
            assertFalse(other.state.value.alreadySplit)
            assertNull(other.state.value.saved)
            assertNotNull(other.state.value.prepared)
        }

    /**
     * iOS GrocerySplitFlowTests.aSplitTheServerRefusedGivesWayToTheOneThere, the sheet's half (the iOS review's finding 2): once the
     * server refuses the saved split (another phone split the receipt first), the sheet says so and Open Split shows the split it kept.
     */
    @Test
    fun `a split the server refused gives way to the one there`() =
        runTest {
            val env = splitShop()
            val vm = sheet(env, receipt(line("Milk", 1.75)))
            runCurrent()
            val refused = BillRef(UUID.randomUUID(), list.id, true)
            vm.saved(refused)
            runCurrent()
            assertEquals(listOf(refused.id), env.watched)
            assertFalse("The saved bill is there: its claim screen shows", vm.state.value.alreadySplit)
            assertEquals(refused, vm.state.value.saved)
            // The server refused it (23505) and the pull brought in the split it kept.
            val kept = BillSnapshot(id = UUID.randomUUID(), currency = "GBP", receiptId = UUID.randomUUID())
            env.kept.value = mapOf(refused.id to kept)
            runCurrent()
            assertTrue(vm.state.value.alreadySplit)
            assertEquals(BillRef(kept.id, list.id, true), vm.state.value.existing)
            vm.openExisting()
            runCurrent()
            assertFalse(vm.state.value.alreadySplit)
            assertEquals(BillRef(kept.id, list.id, true), vm.state.value.saved)
            // The kept bill is watched now, not the refused one: nothing more to say while it's there.
            assertEquals(listOf(refused.id, kept.id), env.watched)
            assertFalse(vm.state.value.alreadySplit)
            // A saved bill the server keeps says nothing.
            val quiet = sheet(splitShop(), receipt(line("Milk", 1.75)))
            runCurrent()
            quiet.saved(BillRef(UUID.randomUUID(), list.id, true))
            runCurrent()
            assertFalse(quiet.state.value.alreadySplit)
        }

    @Test
    fun `an open request has nothing to match`() =
        runTest {
            Dispatchers.setMain(StandardTestDispatcher(testScheduler))
            val env = splitShop()
            val vm = GrocerySplitViewModel(GrocerySplitRequest(list, GrocerySplitRequest.Kind.Open(UUID.randomUUID())), env)
            vm.start(BillWords.ENGLISH)
            runCurrent()
            assertNull(vm.state.value.prepared)
            assertTrue(env.askedAdders.isEmpty())
        }

    // The editor over the split's own draft (iOS BillEditorView.init(grocery:), save and onAlreadySplit)

    private lateinit var room: BillRoom

    private fun TestScope.editor(
        prepared: com.mwbm.clearlist.core.data.GrocerySplitPrepared,
        wrap: (BillStore) -> BillStore = { it },
    ): BillEditorViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        room = BillRoom(StandardTestDispatcher(testScheduler))
        val env = FakeBillEnvironment(wrap(room.store), myUserId = me)
        val vm = BillEditorViewModel(BillEditorRequest.New(prepared.draft, BillScope(list.id, true), grocery = prepared), env)
        vm.start(BillWords.ENGLISH)
        runCurrent()
        return vm
    }

    private fun TestScope.prepared(): com.mwbm.clearlist.core.data.GrocerySplitPrepared {
        val env = splitShop()
        val vm = sheet(env, receipt(line("Milk", 1.75), line("Eggs", 3.25), line("Bread", 2.80)))
        runCurrent()
        return checkNotNull(vm.state.value.prepared)
    }

    @Test
    fun `the editor opens a split with its own people and Who Had What from the matching`() =
        runTest {
            val vm = editor(prepared())
            val form = vm.state.value.form
            assertTrue(form.isGrocerySplit)
            assertEquals(listOf("You", "Sam", "Jo"), form.people.map { it.name })
            assertEquals(listOf(Person.Key.Me, Person.Key.Member(sam), Person.Key.Member(jo)), form.people.map { it.key })
            assertEquals(
                listOf(BillEditorForm.Assignment.One("Sam"), BillEditorForm.Assignment.One("Jo"), BillEditorForm.Assignment.Unclaimed),
                form.lines.map { form.assignment(it) },
            )
            assertEquals(GrocerySplitNote(2, 3, true), form.grocery?.let { GrocerySplitNote(it.matchedLines, it.totalLines, it.offline) })
        }

    @Test
    fun `choosing who had a line is what is saved`() =
        runTest {
            // A list of one: Milk is Pat's (a guest by name), the bread and the eggs are open.
            val env =
                ScriptedSplitEnvironment().apply {
                    members = listOf(member(me, "Alex"))
                    items = listOf(item("Milk", 0, assignedTo = "Pat"))
                }
            val creator = sheet(env, receipt(line("Milk", 1.75), line("Bread", 2.80)))
            runCurrent()
            val sent = mutableListOf<BillDraft>()
            val vm =
                editor(checkNotNull(creator.state.value.prepared)) { inner ->
                    object : BillStore by inner {
                        override suspend fun create(
                            draft: BillDraft,
                            listId: UUID?,
                            people: List<BillPerson>,
                            payer: BillPerson?,
                            mode: BillMode,
                        ): BillSnapshot {
                            sent += draft
                            return inner.create(draft, listId, people, payer, mode)
                        }
                    }
                }
            val form = vm.state.value.form
            assertEquals(listOf("You", "Pat"), form.people.map { it.name })
            val bread = form.lines[1].id
            vm.edit { it.assigningEveryone(bread) }
            vm.save()
            runCurrent()
            val saved =
                checkNotNull(vm.state.value.saved) {
                    vm.state.value.errorMessage
                        .orEmpty()
                }
            val bill = checkNotNull(room.store.bill(saved.id))
            val youId = bill.participants.single { it.kind == BillSnapshot.Participant.Kind.Me }.id
            val patId = bill.participants.single { it.kind == BillSnapshot.Participant.Kind.Guest }.id
            val milkId = bill.lines.single { it.name == "Milk" }.id
            val breadId = bill.lines.single { it.name == "Bread" }.id
            // Milk is Pat's alone, and the bread is now everyone's: You and Pat each have it.
            assertEquals(
                setOf(milkId to patId, breadId to youId, breadId to patId),
                bill.claims.map { it.lineId to it.participantId }.toSet(),
            )
            // The store was handed the receipt's id and each line's people (a personal store keeps no receipt id).
            assertNotNull(sent.single().receiptId)
            assertEquals(
                listOf(listOf(BillPerson.Guest("Pat")), listOf(BillPerson.Me, BillPerson.Guest("Pat"))),
                sent.single().lines.map {
                    it.claimants
                },
            )
        }

    @Test
    fun `an already split receipt is said by the caller, not as an error`() =
        runTest {
            val vm =
                editor(prepared()) { inner ->
                    object : BillStore by inner {
                        override suspend fun create(
                            draft: BillDraft,
                            listId: UUID?,
                            people: List<BillPerson>,
                            payer: BillPerson?,
                            mode: BillMode,
                        ): BillSnapshot = throw BillStoreError.AlreadySplit()
                    }
                }
            vm.save()
            runCurrent()
            assertTrue(vm.state.value.alreadySplit)
            assertNull("no error alert", vm.state.value.errorMessage)
            assertFalse(vm.state.value.saving)
            vm.alreadySplitHandled()
            assertFalse(vm.state.value.alreadySplit)
        }

    private data class GrocerySplitNote(
        val matched: Int,
        val total: Int,
        val offline: Boolean,
    )
}
